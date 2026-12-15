package relais;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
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
 *  - 127.0.0.1:14500  connexion, vers wss://serveur/ws/connexion
 *  - 127.0.0.1:15555  jeu, vers wss://serveur/ws/jeu
 *  - 127.0.0.1:18080  fichiers lang, vers https://serveur/dofus/
 *
 * Le serveur annonce au client l'adresse de son port de jeu : le relais y met la sienne à la place.
 *
 * Lancement : java -m relais/relais.Relais <https://serveur> <commande du client...>
 * Le relais s'arrête avec le client. Journal : emu129-relais.log, dans le dossier temporaire.
 */
public class Relais {
    static final int PORT_CONNEXION = 14500;
    static final int PORT_JEU = 15555;
    static final int PORT_HTTP = 18080;

    static final Path JOURNAL = Path.of(System.getProperty("java.io.tmpdir"), "emu129-relais.log");
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    static String serveur;

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || !args[0].matches("https?://[A-Za-z0-9.-]+(:[0-9]+)?/?")) {
            System.err.println("usage : Relais <https://serveur> <commande du client...>");
            System.exit(2);
        }
        serveur = args[0].replaceFirst("/$", "");
        Files.deleteIfExists(JOURNAL);
        try {
            demarrer();
            log("Relais prêt vers " + serveur);
        } catch (IOException e) {
            // Le client s'ouvre quand même : la configuration « Local » n'a pas besoin du relais.
            log("Relais non démarré, un port est déjà pris (client déjà ouvert ?)", e);
        }
        Process client = new ProcessBuilder(Arrays.asList(args).subList(1, args.length)).inheritIO().start();
        System.exit(client.waitFor());
    }

    /** Ouvre les trois ports, ou aucun : le client ne doit pas parler à deux serveurs différents. */
    static void demarrer() throws IOException {
        InetAddress ici = InetAddress.getByName("127.0.0.1");
        ServerSocket connexion = new ServerSocket(PORT_CONNEXION, 5, ici);
        ServerSocket jeu = null;
        HttpServer http;
        try {
            jeu = new ServerSocket(PORT_JEU, 5, ici);
            http = HttpServer.create(new InetSocketAddress(ici, PORT_HTTP), 0);
        } catch (IOException e) {
            connexion.close();
            if (jeu != null) jeu.close();
            throw e;
        }
        http.createContext("/dofus/", Relais::fichier);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        http.start();
        ecouter(connexion, "/ws/connexion");
        ecouter(jeu, "/ws/jeu");
    }

    static void ecouter(ServerSocket ecoute, String chemin) {
        Thread.ofPlatform().daemon().start(() -> {
            while (true) {
                try {
                    Socket client = ecoute.accept();
                    Thread.ofVirtual().start(() -> relayer(client, chemin));
                } catch (IOException e) {
                    log("Port fermé", e);
                    return;
                }
            }
        });
    }

    static void relayer(Socket client, String chemin) {
        try (client) {
            client.setTcpNoDelay(true);
            WebSocket distant = HTTP.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .header("Origin", serveur)
                    .buildAsync(URI.create(serveur.replaceFirst("^http", "ws") + chemin), new VersClient(client, chemin.equals("/ws/connexion")))
                    .join();
            try {
                byte[] tampon = new byte[65_536];
                int n;
                while ((n = client.getInputStream().read(tampon)) > 0) {
                    distant.sendBinary(ByteBuffer.wrap(tampon, 0, n), true).join();
                }
            } catch (IOException e) {
                // le client a fermé sa connexion, ou le serveur la sienne
            } finally {
                distant.abort();
            }
        } catch (IOException | CompletionException e) {
            log("Connexion impossible à " + serveur + chemin, e);
        }
    }

    /** Écrit dans la connexion du client ce que le serveur envoie. */
    static final class VersClient implements WebSocket.Listener {
        private final Socket client;
        private final boolean connexion;
        /** Début d'un message de connexion dont la fin n'est pas encore arrivée. */
        private final ByteArrayOutputStream attente = new ByteArrayOutputStream();

        VersClient(Socket client, boolean connexion) {
            this.client = client;
            this.connexion = connexion;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket distant, ByteBuffer donnees, boolean fin) {
            byte[] d = new byte[donnees.remaining()];
            donnees.get(d);
            try {
                client.getOutputStream().write(connexion ? messagesComplets(d) : d);
                distant.request(1);
            } catch (IOException e) {
                distant.abort();
            }
            return null;
        }

        /** Messages complets reçus jusqu'ici, terminés par un octet nul. */
        private byte[] messagesComplets(byte[] recu) {
            ByteArrayOutputStream prets = new ByteArrayOutputStream();
            for (byte octet : recu) {
                if (octet != 0) {
                    attente.write(octet);
                } else {
                    prets.writeBytes(adresseDuRelais(attente.toString(StandardCharsets.UTF_8))
                            .getBytes(StandardCharsets.UTF_8));
                    prets.write(0);
                    attente.reset();
                }
            }
            return prets.toByteArray();
        }

        @Override
        public CompletionStage<?> onClose(WebSocket distant, int code, String raison) {
            fermer();
            return null;
        }

        @Override
        public void onError(WebSocket distant, Throwable erreur) {
            log("Connexion au serveur perdue", erreur);
            fermer();
        }

        void fermer() {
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
    static String adresseDuRelais(String message) {
        String ticket;
        if (message.startsWith("AXK") && message.length() > 14) ticket = message.substring(14);
        else if (message.startsWith("AYK")) ticket = message.substring(message.indexOf(';') + 1);
        else return message;
        return "AYK127.0.0.1:" + PORT_JEU + ";" + ticket;
    }

    static void fichier(HttpExchange echange) throws IOException {
        try (echange) {
            HttpRequest demande = HttpRequest.newBuilder(URI.create(serveur + echange.getRequestURI().getRawPath()))
                    .timeout(Duration.ofSeconds(30)).build();
            HttpResponse<byte[]> reponse = HTTP.send(demande, HttpResponse.BodyHandlers.ofByteArray());
            if (reponse.statusCode() != 200) log(reponse.statusCode() + " pour " + demande.uri());
            reponse.headers().firstValue("Content-Type")
                    .ifPresent(type -> echange.getResponseHeaders().set("Content-Type", type));
            byte[] corps = reponse.body();
            echange.sendResponseHeaders(reponse.statusCode(), corps.length == 0 ? -1 : corps.length);
            try (OutputStream sortie = echange.getResponseBody()) {
                sortie.write(corps);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            log("Fichier impossible à récupérer sur " + serveur, e);
            throw e;
        }
    }

    static void log(String message, Throwable erreur) {
        StringWriter detail = new StringWriter();
        erreur.printStackTrace(new PrintWriter(detail));
        log(message + System.lineSeparator() + detail);
    }

    static synchronized void log(String message) {
        try {
            Files.write(JOURNAL, List.of(LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + message),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println(message);
        }
    }
}
