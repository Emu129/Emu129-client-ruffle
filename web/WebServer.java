package web;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Sert le client Dofus 1.29.1 (Ruffle) à un navigateur et relaie ses connexions vers un serveur Emu129.
 *
 *  - GET /...                 fichiers : index.html, ruffle/, client/
 *  - GET /v/<version>/...   mêmes fichiers, que le navigateur garde sans les redemander
 *  - GET /settings.js         réglages dont la page a besoin
 *  - GET /client-manifest.txt liste des fichiers de client/ avec leur empreinte, pour la mise à jour des versions de bureau
 *  - GET /images/...          dessins du jeu pour les pages du site (tools/ExportImages.java)
 *  - GET /game/...            ce que l'Uplauncher installe : liste signée, composants (voir tools/game-manifest.mjs)
 *  - GET /game/client.tar     tous les fichiers de game/files.txt, assemblés à la volée depuis client/
 *  - GET /dofus/...           relayé vers le port HTTP du serveur, pour le lang
 *  - WebSocket /ws/login      relayé en TCP vers le port de connexion
 *  - WebSocket /ws/game/<port>  relayé en TCP vers ce port de jeu, s'il est dans les réglages
 *  - WebSocket /ws/game       relayé vers le premier port de jeu, pour les versions de bureau plus anciennes
 *
 * Seules ces destinations sont joignables. Réglages par variables d'environnement, décrites dans le README.
 * Lancement : java web.WebServer <dossier>
 */
public final class WebServer {
    private final Settings settings;
    private final StaticFiles files;
    private final ClientManifest manifest;
    private final ClientArchive archive;
    private final LangProxy langProxy;
    private final WebSocketRelay webSocketRelay;

    WebServer(Path directory, Settings settings) throws IOException {
        Path root = directory.toAbsolutePath().normalize();
        if (!Files.isRegularFile(root.resolve("index.html"))) {
            throw new IllegalArgumentException("index.html missing from " + root);
        }
        this.settings = settings;
        files = new StaticFiles(root);
        manifest = new ClientManifest(root);
        archive = new ClientArchive(root);
        langProxy = new LangProxy(settings);
        webSocketRelay = new WebSocketRelay(settings);
    }

    public static void main(String[] args) throws IOException {
        Settings settings = Settings.from(System::getenv);
        WebServer server = new WebServer(Path.of(args.length > 0 ? args[0] : "."), settings);
        try (ServerSocket listener = new ServerSocket(settings.port(), 50, InetAddress.getByName(settings.bindAddress()))) {
            Log.log("Ready on port " + settings.port() + ". Emu129 server: " + settings.emuHost() + " (login "
                    + settings.loginPort() + ", game " + settings.gameServers() + ", http " + settings.httpPort()
                    + "), announced game address: " + settings.gameAddress());
            server.serve(listener);
        }
    }

    /** Répond à chaque connexion, jusqu'à la fermeture de l'écoute. */
    void serve(ServerSocket listener) throws IOException {
        while (true) {
            Socket s = listener.accept();
            Thread.ofVirtual().start(() -> handle(s));
        }
    }

    private void handle(Socket s) {
        try (s) {
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            while (true) {
                String request = Http.readLine(in);
                if (request == null || request.isEmpty()) return;
                Map<String, String> headers = new HashMap<>();
                String line;
                while ((line = Http.readLine(in)) != null && !line.isEmpty()) {
                    int i = line.indexOf(':');
                    if (i > 0) headers.put(line.substring(0, i).trim().toLowerCase(), line.substring(i + 1).trim());
                    if (headers.size() > 100) return;
                }
                String[] p = request.split(" ");
                if (p.length < 2 || !p[0].equals("GET") && !p[0].equals("HEAD")) {
                    Http.text(out, 405, "method not allowed");
                    return;
                }
                String path = URLDecoder.decode(p[1].split("\\?", 2)[0].replace("+", "%2B"), StandardCharsets.UTF_8);
                boolean withBody = p[0].equals("GET");
                if ("websocket".equalsIgnoreCase(headers.get("upgrade"))) {
                    webSocketRelay.relay(s, in, out, headers, path);
                    return;
                }
                if (path.equals("/settings.js")) settingsScript(out);
                else if (path.equals("/client-manifest.txt")) manifest.serve(out, withBody,
                        headers.getOrDefault("accept-encoding", "").contains("gzip"));
                else if (path.equals("/game/client.tar")) archive.serve(out, withBody, headers.get("range"));
                else if (path.startsWith("/dofus/") && !path.contains("..")) langProxy.serve(out, p[1], withBody);
                else files.serve(out, path, withBody, headers.get("if-modified-since"),
                        headers.getOrDefault("accept-encoding", "").contains("gzip"));
                if ("close".equalsIgnoreCase(headers.get("connection"))) return;
            }
        } catch (IOException | RuntimeException e) {
            // connexion fermée ou requête illisible
        }
    }

    private void settingsScript(OutputStream out) throws IOException {
        byte[] b = ("window.settings = { gameAddress: \"" + settings.gameAddress() + "\", gamePorts: "
                + settings.gamePorts() + ", version: \"" + files.version() + "\" };\n").getBytes(StandardCharsets.UTF_8);
        Http.header(out, 200, "text/javascript; charset=utf-8", b.length);
        out.write(b);
        out.flush();
    }
}
