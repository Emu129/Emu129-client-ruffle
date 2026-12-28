package relay;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Connexion par Authelia pour le client de bureau (EMU129-90), comme le fait la page /play du site.
 *
 * Si le serveur propose Authelia (GET /api/oidc), une petite fenêtre demande au lancement comment se connecter. Avec
 * Authelia, le navigateur s'ouvre sur /desktop-login/ du site, qui obtient un jeton de jeu à usage unique (session du
 * site, Authelia si besoin) et le renvoie ici, sur 127.0.0.1, avec un state aléatoire. Le client est alors lancé avec
 * le nom du compte et ce jeton : il vise « Perso », « En ligne » et valide l'écran de connexion tout seul.
 * Dans tous les autres cas (mot de passe choisi, annulation, délai dépassé, serveur muet), le client s'ouvre sur
 * l'écran de connexion habituel.
 */
final class DesktopLogin {
    static final Duration WAIT = Duration.ofMinutes(5);

    record Credentials(String username, String token) {
    }

    /** Ce que le joueur choisit et voit : la question posée au lancement, et son navigateur. */
    interface Player {
        boolean choosesAuthelia(String label) throws Exception;

        void browse(URI uri) throws IOException;
    }

    private final String server;
    private final HttpClient http;
    private final RelayLog log;

    DesktopLogin(String server, HttpClient http, RelayLog log) {
        this.server = server;
        this.http = http;
        this.log = log;
    }

    /** Les paramètres à ajouter au client, ou aucun. Ne lève jamais : le jeu doit s'ouvrir quoi qu'il arrive. */
    List<String> parameters() {
        if (GraphicsEnvironment.isHeadless()) {
            log.log("No Authelia login: no graphical session");
            return List.of();
        }
        return parameters(new Screen(log), WAIT);
    }

    List<String> parameters(Player player, Duration wait) {
        try {
            String label = autheliaLabel();
            if (label == null) return List.of();
            log.log("Server offers Authelia login, asking the player");
            if (!player.choosesAuthelia(label)) {
                log.log("Player chose the game password");
                return List.of();
            }
            Credentials credentials = loginInBrowser(player, wait);
            return credentials == null ? List.of() : flashVars(credentials);
        } catch (Exception | Error e) {
            log.log("Authelia login skipped", e);
            return List.of();
        }
    }

    static List<String> flashVars(Credentials credentials) {
        return List.of("-PhtmlLogin=" + credentials.username(), "-PhtmlPassword=" + credentials.token(),
                "-PhtmlConfiguration=Perso", "-PhtmlServer=En ligne");
    }

    /** Ajoute les paramètres juste avant le film (dernier argument). */
    static List<String> withParameters(List<String> command, List<String> parameters) {
        if (parameters.isEmpty() || command.size() < 2) return command;
        List<String> result = new ArrayList<>(command);
        result.addAll(result.size() - 1, parameters);
        return result;
    }

    /** Le texte du bouton si le serveur propose Authelia, sinon null. */
    String autheliaLabel() {
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(server + "/api/oidc"))
                    .timeout(Duration.ofSeconds(5)).header("Accept", "application/json").GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || !response.body().matches("(?s).*\"enabled\"\\s*:\\s*true.*")) {
                log.log("No Authelia login: " + server + "/api/oidc answered " + response.statusCode() + " "
                        + response.body().substring(0, Math.min(120, response.body().length())));
                return null;
            }
            java.util.regex.Matcher label = java.util.regex.Pattern.compile("\"label\"\\s*:\\s*\"([^\"\\\\]{1,60})\"")
                    .matcher(response.body());
            return label.find() ? label.group(1) : "Se connecter avec Authelia";
        } catch (IOException | RuntimeException e) {
            log.log("No Authelia login: " + e);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** Ouvre le navigateur et attend le retour du site ; null si le joueur annule ou tarde. */
    Credentials loginInBrowser(Player player, Duration wait) throws Exception {
        String state = randomState();
        CompletableFuture<Credentials> received = new CompletableFuture<>();
        HttpServer callback = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        callback.createContext("/callback", exchange -> receive(exchange, state, received));
        callback.start();
        Waiting waiting = null;
        try {
            int port = callback.getAddress().getPort();
            player.browse(URI.create(server + "/desktop-login/?port=" + port + "&state=" + state));
            waiting = Waiting.open(received);
            Credentials credentials = received.get(wait.toMillis(), TimeUnit.MILLISECONDS);
            log.log("Authelia login received for " + credentials.username());
            return credentials;
        } catch (TimeoutException | java.util.concurrent.CancellationException e) {
            log.log("Authelia login cancelled or too slow");
            return null;
        } finally {
            if (waiting != null) waiting.close();
            // laisse le temps à la page de réponse de partir
            callback.stop(1);
        }
    }

    static void receive(HttpExchange exchange, String state, CompletableFuture<Credentials> received) throws IOException {
        Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
        String username = query.getOrDefault("username", "");
        String token = query.getOrDefault("token", "");
        boolean valid = "GET".equals(exchange.getRequestMethod()) && state.equals(query.get("state"))
                && username.matches("[A-Za-z0-9_-]{1,32}") && token.matches("~[A-Za-z0-9_-]{8,64}")
                && !received.isDone();
        String text = valid ? "Connexion réussie : le jeu s'ouvre. Tu peux fermer cet onglet."
                : "Lien de connexion invalide ou déjà utilisé : relance le client.";
        byte[] body = ("<!DOCTYPE html><html lang=\"fr\"><head><meta charset=\"utf-8\"><title>Dofus</title></head>"
                + "<body style=\"font-family:sans-serif;margin:3em\"><p>" + text + "</p></body></html>")
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().add("Cache-Control", "no-store");
        exchange.getResponseHeaders().add("Referrer-Policy", "no-referrer");
        exchange.sendResponseHeaders(valid ? 200 : 400, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
        if (valid) received.complete(new Credentials(username, token));
    }

    static Map<String, String> query(String raw) {
        Map<String, String> values = new HashMap<>();
        if (raw == null) return values;
        for (String pair : raw.split("&")) {
            int equals = pair.indexOf('=');
            if (equals <= 0) continue;
            values.putIfAbsent(URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
        }
        return values;
    }

    static String randomState() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Le vrai joueur : une fenêtre pour la question, le navigateur par défaut pour la connexion. */
    static final class Screen implements Player {
        private final RelayLog log;

        Screen(RelayLog log) {
            this.log = log;
        }

        @Override
        public boolean choosesAuthelia(String label) throws Exception {
            Object[] options = {label, "Mot de passe du jeu"};
            int[] choice = new int[1];
            SwingUtilities.invokeAndWait(() -> choice[0] = JOptionPane.showOptionDialog(null,
                    "Comment veux-tu te connecter ?", "Dofus", JOptionPane.DEFAULT_OPTION,
                    JOptionPane.QUESTION_MESSAGE, null, options, options[0]));
            return choice[0] == 0;
        }

        /**
         * Ouvre l'adresse dans le navigateur par défaut. java.awt.Desktop ne sait pas toujours le faire (sous Linux, il
         * dépend de GTK) : on passe alors par la commande du système.
         */
        @Override
        public void browse(URI uri) throws IOException {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                try {
                    Desktop.getDesktop().browse(uri);
                    return;
                } catch (IOException | UnsupportedOperationException e) {
                    log.log("java.awt.Desktop cannot open the browser, trying the system command: " + e);
                }
            }
            String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
            List<String> command = os.contains("win") ? List.of("rundll32", "url.dll,FileProtocolHandler", uri.toString())
                    : os.contains("mac") ? List.of("open", uri.toString()) : List.of("xdg-open", uri.toString());
            new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        }
    }

    /** « Connexion dans ton navigateur… » avec un bouton Annuler, qui lance alors le jeu sans connexion. */
    static final class Waiting implements AutoCloseable {
        private javax.swing.JDialog dialog;

        static Waiting open(CompletableFuture<Credentials> received) {
            Waiting waiting = new Waiting();
            if (GraphicsEnvironment.isHeadless()) return waiting;
            SwingUtilities.invokeLater(() -> {
                JOptionPane pane = new JOptionPane("Connecte-toi dans ton navigateur, le jeu s'ouvrira ensuite.",
                        JOptionPane.INFORMATION_MESSAGE, JOptionPane.DEFAULT_OPTION, null,
                        new Object[] {"Annuler"});
                waiting.dialog = pane.createDialog("Dofus");
                waiting.dialog.setModal(false);
                pane.addPropertyChangeListener(JOptionPane.VALUE_PROPERTY, event -> {
                    if ("Annuler".equals(event.getNewValue())) received.cancel(false);
                });
                waiting.dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                    @Override
                    public void windowClosed(java.awt.event.WindowEvent event) {
                        if (!received.isDone()) received.cancel(false);
                    }
                });
                if (!received.isDone()) waiting.dialog.setVisible(true);
            });
            return waiting;
        }

        @Override
        public void close() {
            SwingUtilities.invokeLater(() -> {
                if (dialog != null) dialog.dispose();
            });
        }
    }
}
