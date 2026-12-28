package relay;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/**
 * Relie un client de bureau à un serveur Emu129 hébergé derrière HTTPS, par le même chemin que la version navigateur.
 *
 *  - 127.0.0.1:14500  connexion, vers wss://serveur/ws/login
 *  - 127.0.0.1:15555  premier serveur de jeu annoncé, vers wss://serveur/ws/game/<port>
 *  - un port libre par autre serveur de jeu, ouvert quand le joueur le choisit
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
public final class Relay {
    static final String USAGE = "usage: Relay <https://server> [--update-client] <client command...>";

    private final String site;
    private final RelayLog log;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    Relay(String site, RelayLog log) {
        this.site = site;
        this.log = log;
    }

    public static void main(String[] args) throws Exception {
        System.exit(run(args));
    }

    /** Fait tout le travail du relais et rend le code de sortie du programme. */
    static int run(String[] args) throws IOException, InterruptedException {
        if (args.length < 2 || !args[0].matches("https?://[A-Za-z0-9.-]+(:[0-9]+)?/?")) {
            System.err.println(USAGE);
            return 2;
        }
        Relay relay = new Relay(args[0].replaceFirst("/$", ""), new RelayLog(RelayLog.defaultFile()));
        if (args[1].equals("--serve")) return relay.serve(System.in, System.out);
        boolean updateClient = args[1].equals("--update-client");
        List<String> command = List.copyOf(Arrays.asList(args).subList(updateClient ? 2 : 1, args.length));
        if (command.isEmpty()) {
            System.err.println(USAGE);
            return 2;
        }
        return relay.play(command, updateClient);
    }

    /** Relais, puis client du joueur ; rend le code de sortie du client. */
    int play(List<String> command, boolean updateClient) throws IOException, InterruptedException {
        log.clear();
        RelayServer.Listeners listeners = null;
        try {
            listeners = new RelayServer(site, http, log).start();
            log.log("Relay ready for " + site);
            // Seulement ici : si un port est déjà pris, un client tourne peut-être déjà dans ce dossier.
            if (updateClient) new ClientUpdater(site, Path.of(""), http, log).update();
        } catch (IOException e) {
            // Le client s'ouvre quand même : le serveur « Local » n'a pas besoin du relais, et « En ligne » passe par
            // le relais du client déjà ouvert.
            log.log("Relay not started, a port is already in use (client already open?)", e);
        }
        try {
            // Connexion par Authelia si le serveur la propose et que le joueur la choisit (EMU129-90). Elle ne dépend
            // pas des ports du relais : elle marche aussi quand un autre client tient déjà le relais.
            command = DesktopLogin.withParameters(command, new DesktopLogin(site, http, log).parameters());
            Process client = new ProcessBuilder(FrameRate.withFrameRate(command)).inheritIO().start();
            return client.waitFor();
        } finally {
            if (listeners != null) listeners.close();
        }
    }

    /** Relais seul, sans client : voir la documentation de la classe. S'arrête quand l'entrée se ferme. */
    int serve(InputStream input, PrintStream output) throws IOException {
        log.clear();
        RelayServer.Listeners listeners;
        try {
            listeners = new RelayServer(site, http, log).start();
        } catch (IOException e) {
            log.log("Relay not started, a port is already in use (another client open?)", e);
            output.println("PORT_IN_USE");
            return 3;
        }
        try (listeners) {
            log.log("Relay ready for " + site);
            output.println("READY");
            input.transferTo(OutputStream.nullOutputStream());
            log.log("Relay stopped");
            return 0;
        }
    }
}
