import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPOutputStream;

/**
 * Sert le client Dofus 1.29.1 (Ruffle) à un navigateur et relaie ses connexions vers un serveur Emu129.
 *
 *  - GET /...                 fichiers : index.html, ruffle/, client/
 *  - GET /v/<version>/...   mêmes fichiers, que le navigateur garde sans les redemander
 *  - GET /reglages.js         réglages dont la page a besoin
 *  - GET /dofus/...           relayé vers le port HTTP du serveur, pour le lang
 *  - WebSocket /ws/connexion  relayé en TCP vers le port de connexion
 *  - WebSocket /ws/jeu        relayé en TCP vers le port de jeu
 *
 * Seules ces destinations sont joignables. Réglages par variables d'environnement, décrites dans le README.
 * Lancement : java Serveur <dossier>
 */
public class Serveur {
    static final String HOTE = hote("EMU_HOST", "127.0.0.1");
    static final int PORT_CONNEXION = port("EMU_LOGIN_PORT", 450);
    static final int PORT_JEU = port("EMU_GAME_PORT", 5555);
    static final int PORT_HTTP = port("EMU_HTTP_PORT", 8080);
    static final String ADRESSE_JEU = hote("EMU_PUBLIC_ADDRESS", "127.0.0.1");
    static final String ECOUTE = hote("BIND_ADDRESS", "127.0.0.1");
    static final int PORT = port("PORT", 8000);

    static final int TRAME_MAX = 1 << 20;
    static final int LIGNE_MAX = 16_384;
    static final int DELAI_MS = 10_000;

    static Path racine;
    /** Change quand les fichiers changent : date la plus récente des fichiers que chaque construction réécrit. */
    static String version;
    static final Map<Path, byte[]> COMPRESSES = new ConcurrentHashMap<>();

    public static void main(String[] args) throws IOException {
        racine = Path.of(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        if (!Files.isRegularFile(racine.resolve("index.html"))) {
            throw new IllegalArgumentException("index.html absent de " + racine);
        }
        version = version();
        try (ServerSocket ecoute = new ServerSocket(PORT, 50, InetAddress.getByName(ECOUTE))) {
            log("Prêt sur le port " + PORT + ". Serveur Emu129 : " + HOTE + " (connexion " + PORT_CONNEXION + ", jeu "
                    + PORT_JEU + ", http " + PORT_HTTP + "), adresse de jeu annoncée : " + ADRESSE_JEU);
            while (true) {
                Socket s = ecoute.accept();
                Thread.ofVirtual().start(() -> traiter(s));
            }
        }
    }

    // ---------- Réglages ----------

    static String variable(String nom, String defaut) {
        String v = System.getenv(nom);
        return v == null || v.isBlank() ? defaut : v.trim();
    }

    static String version() throws IOException {
        long date = 0;
        for (String nom : new String[] {"index.html", "client/loader.swf", "client/modules/core.swf"}) {
            Path f = racine.resolve(nom);
            if (Files.exists(f)) date = Math.max(date, Files.getLastModifiedTime(f).toMillis());
        }
        return Long.toString(date, 36);
    }

    static String hote(String nom, String defaut) {
        String v = variable(nom, defaut);
        if (!v.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException(nom + " invalide : " + v);
        }
        return v;
    }

    static int port(String nom, int defaut) {
        String v = variable(nom, String.valueOf(defaut));
        if (!v.matches("[0-9]{1,5}") || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 65_535) {
            throw new IllegalArgumentException(nom + " invalide : " + v);
        }
        return Integer.parseInt(v);
    }

    static synchronized void log(String message) {
        System.out.println(LocalTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + message);
    }

    // ---------- HTTP ----------

    static void traiter(Socket s) {
        try (s) {
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            while (true) {
                String requete = lireLigne(in);
                if (requete == null || requete.isEmpty()) return;
                Map<String, String> entetes = new HashMap<>();
                String ligne;
                while ((ligne = lireLigne(in)) != null && !ligne.isEmpty()) {
                    int i = ligne.indexOf(':');
                    if (i > 0) entetes.put(ligne.substring(0, i).trim().toLowerCase(), ligne.substring(i + 1).trim());
                    if (entetes.size() > 100) return;
                }
                String[] p = requete.split(" ");
                if (p.length < 2 || !p[0].equals("GET") && !p[0].equals("HEAD")) {
                    texte(out, 405, "méthode refusée");
                    return;
                }
                String chemin = URLDecoder.decode(p[1].split("\\?", 2)[0].replace("+", "%2B"), StandardCharsets.UTF_8);
                boolean corps = p[0].equals("GET");
                if ("websocket".equalsIgnoreCase(entetes.get("upgrade"))) {
                    webSocket(s, in, out, entetes, chemin);
                    return;
                }
                if (chemin.equals("/reglages.js")) reglages(out);
                else if (chemin.startsWith("/dofus/") && !chemin.contains("..")) relaisHttp(out, p[1], corps);
                else fichier(out, chemin, corps, entetes.get("if-modified-since"),
                        entetes.getOrDefault("accept-encoding", "").contains("gzip"));
                if ("close".equalsIgnoreCase(entetes.get("connection"))) return;
            }
        } catch (IOException | RuntimeException e) {
            // connexion fermée ou requête illisible
        }
    }

    static String lireLigne(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') b.write(c);
            if (b.size() > LIGNE_MAX) throw new IOException("ligne trop longue");
        }
        return c == -1 && b.size() == 0 ? null : b.toString(StandardCharsets.ISO_8859_1);
    }

    static String type(String nom) {
        return switch (nom.substring(nom.lastIndexOf('.') + 1).toLowerCase()) {
            case "html" -> "text/html; charset=utf-8";
            case "js" -> "text/javascript; charset=utf-8";
            case "wasm" -> "application/wasm";
            case "swf" -> "application/x-shockwave-flash";
            case "xml" -> "text/xml";
            case "css" -> "text/css";
            case "txt" -> "text/plain";
            case "json", "map" -> "application/json";
            default -> "application/octet-stream";
        };
    }

    static void entete(OutputStream out, int code, String type, long taille, String... autres) throws IOException {
        entete(out, code, type, taille, "no-cache", autres);
    }

    static void entete(OutputStream out, int code, String type, long taille, String cache, String[] autres)
            throws IOException {
        out.write(("HTTP/1.1 " + code + (code < 400 ? " OK" : " Erreur") + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + taille + "\r\nCache-Control: " + cache + "\r\nX-Content-Type-Options: nosniff\r\n"
                + String.join("", autres) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
    }

    static void texte(OutputStream out, int code, String message) throws IOException {
        byte[] b = message.getBytes(StandardCharsets.UTF_8);
        entete(out, code, "text/plain; charset=utf-8", b.length);
        out.write(b);
        out.flush();
    }

    static void reglages(OutputStream out) throws IOException {
        byte[] b = ("window.reglages = { adresseJeu: \"" + ADRESSE_JEU + "\", portJeu: " + PORT_JEU
                + ", version: \"" + version + "\" };\n")
                .getBytes(StandardCharsets.UTF_8);
        entete(out, 200, "text/javascript; charset=utf-8", b.length);
        out.write(b);
        out.flush();
    }

    static void fichier(OutputStream out, String chemin, boolean corps, String depuis, boolean gzip) throws IOException {
        String prefixe = "/v/" + version + "/";
        boolean fige = chemin.startsWith(prefixe) || chemin.endsWith(".wasm");    // Ruffle met une empreinte dans ce nom
        if (chemin.startsWith(prefixe)) chemin = chemin.substring(prefixe.length() - 1);
        String cache = fige ? "public, max-age=31536000, immutable" : "no-cache";
        if (chemin.endsWith("/")) chemin += "index.html";
        Path f;
        try {
            f = racine.resolve(chemin.substring(1)).normalize();
        } catch (InvalidPathException e) {
            f = racine;    // le client demande parfois une URL réduite à des guillemets
        }
        if (!f.startsWith(racine) || !Files.isRegularFile(f)) {
            texte(out, 404, "introuvable");
            return;
        }
        // Le navigateur garde les fichiers et demande seulement s'ils ont changé.
        String date = DateTimeFormatter.RFC_1123_DATE_TIME.format(
                Files.getLastModifiedTime(f).toInstant().atOffset(ZoneOffset.UTC));
        if (date.equals(depuis)) {
            out.write(("HTTP/1.1 304 Not Modified\r\nCache-Control: " + cache + "\r\nLast-Modified: " + date + "\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
        } else {
            String derniere = "Last-Modified: " + date + "\r\n";
            // Les SWF et les sons sont déjà compressés.
            if (gzip && f.toString().matches(".*\\.(js|wasm|html|xml|css)")) {
                byte[] b = COMPRESSES.computeIfAbsent(f, Serveur::compresser);
                entete(out, 200, type(f.toString()), b.length, cache,
                        new String[] {derniere, "Content-Encoding: gzip\r\nVary: Accept-Encoding\r\n"});
                if (corps) out.write(b);
            } else {
                entete(out, 200, type(f.toString()), Files.size(f), cache, new String[] {derniere});
                if (corps) Files.copy(f, out);
            }
        }
        out.flush();
    }

    static byte[] compresser(Path f) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (OutputStream gz = new GZIPOutputStream(b)) {
            Files.copy(f, gz);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return b.toByteArray();
    }

    static void relaisHttp(OutputStream out, String cible, boolean corps) throws IOException {
        byte[] b;
        int code;
        String type;
        try {
            HttpURLConnection c = (HttpURLConnection) URI.create("http://" + HOTE + ":" + PORT_HTTP + cible).toURL()
                    .openConnection();
            c.setConnectTimeout(DELAI_MS);
            c.setReadTimeout(DELAI_MS);
            c.setInstanceFollowRedirects(false);
            code = c.getResponseCode();
            try (InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream()) {
                b = is == null ? new byte[0] : is.readAllBytes();
            }
            type = c.getContentType() == null ? type(cible) : c.getContentType();
        } catch (IOException e) {
            log("Serveur Emu129 injoignable sur " + HOTE + ":" + PORT_HTTP + " : " + e.getMessage());
            texte(out, 502, "serveur Emu129 injoignable");
            return;
        }
        entete(out, code, type, b.length);
        if (corps) out.write(b);
        out.flush();
    }

    // ---------- WebSocket <-> TCP ----------

    static void webSocket(Socket s, InputStream brut, OutputStream out, Map<String, String> entetes, String chemin)
            throws IOException {
        int port;
        if (chemin.equals("/ws/connexion")) port = PORT_CONNEXION;
        else if (chemin.equals("/ws/jeu")) port = PORT_JEU;
        else {
            texte(out, 404, "introuvable");
            return;
        }
        // Un autre site ouvert dans le même navigateur ne doit pas pouvoir utiliser ce relais.
        String origine = entetes.get("origin");
        String cle = entetes.get("sec-websocket-key");
        if (cle == null || origine == null || !origine.replaceFirst("^https?://", "").equalsIgnoreCase(entetes.get("host"))) {
            texte(out, 403, "origine refusée");
            return;
        }
        String reponse = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + acceptation(cle) + "\r\n";
        String protocole = entetes.get("sec-websocket-protocol");
        if (protocole != null) reponse += "Sec-WebSocket-Protocol: " + protocole.split(",")[0].trim() + "\r\n";
        out.write((reponse + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.flush();

        try (Socket tcp = new Socket()) {
            try {
                tcp.connect(new InetSocketAddress(HOTE, port), DELAI_MS);
            } catch (IOException e) {
                log("Serveur Emu129 injoignable sur " + HOTE + ":" + port + " : " + e.getMessage());
                trame(out, 0x8, new byte[0]);
                return;
            }
            tcp.setTcpNoDelay(true);
            s.setTcpNoDelay(true);
            InputStream duServeur = tcp.getInputStream();
            OutputStream versServeur = tcp.getOutputStream();
            Thread.ofVirtual().start(() -> versNavigateur(s, duServeur, out));
            versServeur(new DataInputStream(brut), versServeur, out);
        }
    }

    static String acceptation(String cle) throws IOException {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((cle + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1)));
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    static void versNavigateur(Socket s, InputStream duServeur, OutputStream out) {
        byte[] tampon = new byte[65_536];
        try (s) {
            int n;
            while ((n = duServeur.read(tampon)) > 0) trame(out, 0x2, Arrays.copyOf(tampon, n));
            trame(out, 0x8, new byte[0]);
        } catch (IOException e) {
            // une des deux connexions est fermée
        }
    }

    static void versServeur(DataInputStream in, OutputStream versServeur, OutputStream out) throws IOException {
        while (true) {
            int b0 = in.read();
            if (b0 < 0) return;
            int b1 = in.readUnsignedByte();
            int code = b0 & 0x0f;
            long taille = b1 & 0x7f;
            if (taille == 126) taille = in.readUnsignedShort();
            else if (taille == 127) taille = in.readLong();
            if (taille < 0 || taille > TRAME_MAX || (b1 & 0x80) == 0) throw new IOException("trame refusée");
            byte[] masque = new byte[4];
            in.readFully(masque);
            byte[] d = new byte[(int) taille];
            in.readFully(d);
            for (int i = 0; i < d.length; i++) d[i] ^= masque[i % 4];
            if (code == 0x8) return;
            if (code == 0x9) trame(out, 0xA, d);
            else if (code <= 0x2) {
                versServeur.write(d);
                versServeur.flush();
            }
        }
    }

    static void trame(OutputStream out, int code, byte[] d) throws IOException {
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
