import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPOutputStream;

/**
 * Sert le client Dofus 1.29.1 (Ruffle) à un navigateur et relaie ses connexions vers un serveur Emu129.
 *
 *  - GET /...                 fichiers : index.html, ruffle/, client/
 *  - GET /v/<version>/...   mêmes fichiers, que le navigateur garde sans les redemander
 *  - GET /settings.js         réglages dont la page a besoin
 *  - GET /client-manifest.txt liste des fichiers de client/ avec leur empreinte, pour la mise à jour des versions de bureau
 *  - GET /game/...            ce que l'Uplauncher installe : liste signée, composants (voir tools/game-manifest.mjs)
 *  - GET /game/client.tar     tous les fichiers de game/files.txt, assemblés à la volée depuis client/
 *  - GET /dofus/...           relayé vers le port HTTP du serveur, pour le lang
 *  - WebSocket /ws/login      relayé en TCP vers le port de connexion
 *  - WebSocket /ws/game       relayé en TCP vers le port de jeu
 *
 * Seules ces destinations sont joignables. Réglages par variables d'environnement, décrites dans le README.
 * Lancement : java WebServer <dossier>
 */
public class WebServer {
    static final String EMU_HOST = host("EMU_HOST", "127.0.0.1");
    static final int LOGIN_PORT = port("EMU_LOGIN_PORT", 450);
    static final int GAME_PORT = port("EMU_GAME_PORT", 5555);
    static final int HTTP_PORT = port("EMU_HTTP_PORT", 8080);
    static final String GAME_ADDRESS = host("EMU_PUBLIC_ADDRESS", "127.0.0.1");
    static final String BIND_ADDRESS = host("BIND_ADDRESS", "127.0.0.1");
    static final int PORT = port("PORT", 8000);

    static final int MAX_FRAME = 1 << 20;
    static final int MAX_LINE = 16_384;
    static final int TIMEOUT_MS = 10_000;
    static final int TAR_BLOCK = 512;

    static Path root;
    /** Change quand les fichiers changent : date la plus récente des fichiers que chaque construction réécrit. */
    static String version;
    static final Map<Path, byte[]> COMPRESSED = new ConcurrentHashMap<>();
    /** Calculée à la première demande : les fichiers ne changent pas tant que le serveur tourne. */
    static volatile byte[][] manifest;    // texte, puis le même compressé

    public static void main(String[] args) throws IOException {
        root = Path.of(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        if (!Files.isRegularFile(root.resolve("index.html"))) {
            throw new IllegalArgumentException("index.html missing from " + root);
        }
        version = version();
        try (ServerSocket listener = new ServerSocket(PORT, 50, InetAddress.getByName(BIND_ADDRESS))) {
            log("Ready on port " + PORT + ". Emu129 server: " + EMU_HOST + " (login " + LOGIN_PORT + ", game "
                    + GAME_PORT + ", http " + HTTP_PORT + "), announced game address: " + GAME_ADDRESS);
            while (true) {
                Socket s = listener.accept();
                Thread.ofVirtual().start(() -> handle(s));
            }
        }
    }

    // ---------- Réglages ----------

    static String env(String name, String defaultValue) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? defaultValue : v.trim();
    }

    static String version() throws IOException {
        long date = 0;
        for (String name : new String[] {"index.html", "client/loader.swf", "client/modules/core.swf"}) {
            Path f = root.resolve(name);
            if (Files.exists(f)) date = Math.max(date, Files.getLastModifiedTime(f).toMillis());
        }
        return Long.toString(date, 36);
    }

    static String host(String name, String defaultValue) {
        String v = env(name, defaultValue);
        if (!v.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException(name + " is invalid: " + v);
        }
        return v;
    }

    static int port(String name, int defaultValue) {
        String v = env(name, String.valueOf(defaultValue));
        if (!v.matches("[0-9]{1,5}") || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 65_535) {
            throw new IllegalArgumentException(name + " is invalid: " + v);
        }
        return Integer.parseInt(v);
    }

    static synchronized void log(String message) {
        System.out.println(LocalTime.now().truncatedTo(ChronoUnit.SECONDS) + " " + message);
    }

    // ---------- HTTP ----------

    static void handle(Socket s) {
        try (s) {
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            while (true) {
                String request = readLine(in);
                if (request == null || request.isEmpty()) return;
                Map<String, String> headers = new HashMap<>();
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    int i = line.indexOf(':');
                    if (i > 0) headers.put(line.substring(0, i).trim().toLowerCase(), line.substring(i + 1).trim());
                    if (headers.size() > 100) return;
                }
                String[] p = request.split(" ");
                if (p.length < 2 || !p[0].equals("GET") && !p[0].equals("HEAD")) {
                    text(out, 405, "method not allowed");
                    return;
                }
                String path = URLDecoder.decode(p[1].split("\\?", 2)[0].replace("+", "%2B"), StandardCharsets.UTF_8);
                boolean withBody = p[0].equals("GET");
                if ("websocket".equalsIgnoreCase(headers.get("upgrade"))) {
                    webSocket(s, in, out, headers, path);
                    return;
                }
                if (path.equals("/settings.js")) settings(out);
                else if (path.equals("/client-manifest.txt")) manifest(out, withBody,
                        headers.getOrDefault("accept-encoding", "").contains("gzip"));
                else if (path.equals("/game/client.tar")) clientArchive(out, withBody, headers.get("range"));
                else if (path.startsWith("/dofus/") && !path.contains("..")) proxyHttp(out, p[1], withBody);
                else serveFile(out, path, withBody, headers.get("if-modified-since"),
                        headers.getOrDefault("accept-encoding", "").contains("gzip"));
                if ("close".equalsIgnoreCase(headers.get("connection"))) return;
            }
        } catch (IOException | RuntimeException e) {
            // connexion fermée ou requête illisible
        }
    }

    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') b.write(c);
            if (b.size() > MAX_LINE) throw new IOException("line too long");
        }
        return c == -1 && b.size() == 0 ? null : b.toString(StandardCharsets.ISO_8859_1);
    }

    static String contentType(String name) {
        return switch (name.substring(name.lastIndexOf('.') + 1).toLowerCase()) {
            case "html" -> "text/html; charset=utf-8";
            case "js" -> "text/javascript; charset=utf-8";
            case "wasm" -> "application/wasm";
            case "swf" -> "application/x-shockwave-flash";
            case "xml" -> "text/xml";
            case "css" -> "text/css";
            case "ico" -> "image/x-icon";
            case "png" -> "image/png";
            case "txt" -> "text/plain";
            case "json", "map" -> "application/json";
            default -> "application/octet-stream";
        };
    }

    static void header(OutputStream out, int code, String contentType, long length, String... extra) throws IOException {
        header(out, code, contentType, length, "no-cache", extra);
    }

    static void header(OutputStream out, int code, String contentType, long length, String cache, String[] extra)
            throws IOException {
        out.write(("HTTP/1.1 " + code + (code < 400 ? " OK" : " Error") + "\r\nContent-Type: " + contentType
                + "\r\nContent-Length: " + length + "\r\nCache-Control: " + cache + "\r\nX-Content-Type-Options: nosniff\r\n"
                + String.join("", extra) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
    }

    static void text(OutputStream out, int code, String message) throws IOException {
        byte[] b = message.getBytes(StandardCharsets.UTF_8);
        header(out, code, "text/plain; charset=utf-8", b.length);
        out.write(b);
        out.flush();
    }

    static void settings(OutputStream out) throws IOException {
        byte[] b = ("window.settings = { gameAddress: \"" + GAME_ADDRESS + "\", gamePort: " + GAME_PORT
                + ", version: \"" + version + "\" };\n")
                .getBytes(StandardCharsets.UTF_8);
        header(out, 200, "text/javascript; charset=utf-8", b.length);
        out.write(b);
        out.flush();
    }

    /**
     * Une ligne par fichier de client/ : empreinte SHA-256, taille, puis chemin relatif avec des « / ».
     * Le chemin vient en dernier, car il peut contenir des espaces.
     */
    static void manifest(OutputStream out, boolean withBody, boolean gzip) throws IOException {
        byte[][] m = manifest;
        if (m == null) {
            synchronized (WebServer.class) {
                if (manifest == null) {
                    byte[] plain = buildManifest();
                    manifest = new byte[][] {plain, gzip(plain)};
                }
                m = manifest;
            }
        }
        byte[] body = gzip ? m[1] : m[0];
        header(out, 200, "text/plain; charset=utf-8", body.length, "no-cache",
                gzip ? new String[] {"Content-Encoding: gzip\r\nVary: Accept-Encoding\r\n"} : new String[0]);
        if (withBody) out.write(body);
        out.flush();
    }

    static byte[] buildManifest() throws IOException {
        Path client = root.resolve("client");
        StringBuilder b = new StringBuilder();
        try (var files = Files.walk(client)) {
            for (Path f : files.filter(Files::isRegularFile).sorted().toList()) {
                String name = client.relativize(f).toString().replace('\\', '/');
                b.append(sha256(f)).append(' ').append(Files.size(f)).append(' ').append(name).append('\n');
            }
        }
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Archive .tar du client, pour une première installation : 27 000 fichiers en un seul téléchargement. Les fichiers
     * sont déjà compressés (5 % à gagner), l'assembler ici évite de les stocker deux fois dans l'image.
     *
     * L'ordre et la taille de chaque fichier viennent de files.txt : l'Uplauncher sait où commence chacun, et reprend un
     * téléchargement interrompu avec « Range: bytes=<début>- ».
     */
    static void clientArchive(OutputStream socket, boolean withBody, String range) throws IOException {
        Path list = root.resolve("game/files.txt");
        if (!Files.isRegularFile(list)) {
            text(socket, 404, "not found");
            return;
        }
        record Entry(String name, long size) {
        }
        long wanted = rangeStart(range);
        long start = 0;    // reste à 0, donc archive entière, si la reprise demandée ne tombe pas au début d'un fichier
        List<Entry> entries = new ArrayList<>();
        long total = 0;
        for (String line : Files.readAllLines(list)) {
            String[] p = line.split(" ", 3);
            Entry e = new Entry(p[2], Long.parseLong(p[1]));
            if (total == wanted) {
                start = wanted;
                entries.clear();
            }
            entries.add(e);
            total += TAR_BLOCK + e.size() + tarPadding(e.size());
        }
        total += 2 * TAR_BLOCK;    // deux blocs vides terminent l'archive
        // X-Accel-Buffering : nginx transmet au fur et à mesure, sans copier l'archive sur son disque.
        String extra = "X-Accel-Buffering: no\r\nAccept-Ranges: bytes\r\n";
        if (start > 0) extra += "Content-Range: bytes " + start + "-" + (total - 1) + "/" + total + "\r\n";
        header(socket, start > 0 ? 206 : 200, "application/x-tar", total - start, "no-cache", new String[] {extra});
        if (withBody) {
            OutputStream out = new BufferedOutputStream(socket, 65_536);
            for (Entry e : entries) {
                out.write(tarHeader(e.name(), e.size()));
                Files.copy(root.resolve("client").resolve(e.name()), out);
                out.write(new byte[tarPadding(e.size())]);
            }
            out.write(new byte[2 * TAR_BLOCK]);
            out.flush();
        }
        socket.flush();
    }

    /** Début demandé par « Range: bytes=<début>- », 0 sans cet en-tête ou s'il a une autre forme. */
    static long rangeStart(String range) {
        return range != null && range.matches("bytes=[0-9]{1,15}-") ? Long.parseLong(range.substring(6, range.length() - 1)) : 0;
    }

    static int tarPadding(long size) {
        return (int) ((TAR_BLOCK - size % TAR_BLOCK) % TAR_BLOCK);
    }

    /** En-tête ustar d'un fichier ordinaire. */
    static byte[] tarHeader(String name, long size) throws IOException {
        byte[] path = name.getBytes(StandardCharsets.UTF_8);
        if (path.length > 100) throw new IOException("path too long for the archive: " + name);
        byte[] h = new byte[TAR_BLOCK];
        System.arraycopy(path, 0, h, 0, path.length);
        // droits, propriétaire, groupe, taille, date, somme de contrôle (des espaces pendant son calcul), type fichier
        byte[] fields = String.format("0000644\0%07o\0%07o\0%011o\0%011o\0        0", 0, 0, size, 0)
                .getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(fields, 0, h, 100, fields.length);
        byte[] magic = "ustar\00000".getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(magic, 0, h, 257, magic.length);
        int sum = 0;
        for (byte b : h) sum += b & 0xff;
        System.arraycopy(String.format("%06o\0 ", sum).getBytes(StandardCharsets.ISO_8859_1), 0, h, 148, 8);
        return h;
    }

    static String sha256(Path f) throws IOException {
        try (InputStream in = Files.newInputStream(f)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65_536];
            int n;
            while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    static byte[] gzip(byte[] data) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (OutputStream gz = new GZIPOutputStream(b)) {
            gz.write(data);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return b.toByteArray();
    }

    static void serveFile(OutputStream out, String path, boolean withBody, String since, boolean gzip) throws IOException {
        String prefix = "/v/" + version + "/";
        boolean immutable = path.startsWith(prefix) || path.endsWith(".wasm");    // Ruffle met une empreinte dans ce nom
        if (path.startsWith(prefix)) path = path.substring(prefix.length() - 1);
        String cache = immutable ? "public, max-age=31536000, immutable" : "no-cache";
        if (path.endsWith("/")) path += "index.html";
        Path f;
        try {
            f = root.resolve(path.substring(1)).normalize();
        } catch (InvalidPathException e) {
            f = root;    // le client demande parfois une URL réduite à des guillemets
        }
        if (!f.startsWith(root) || !Files.isRegularFile(f)) {
            text(out, 404, "not found");
            return;
        }
        // Le navigateur garde les fichiers et demande seulement s'ils ont changé.
        String date = DateTimeFormatter.RFC_1123_DATE_TIME.format(
                Files.getLastModifiedTime(f).toInstant().atOffset(ZoneOffset.UTC));
        if (date.equals(since)) {
            out.write(("HTTP/1.1 304 Not Modified\r\nCache-Control: " + cache + "\r\nLast-Modified: " + date + "\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
        } else {
            String lastModified = "Last-Modified: " + date + "\r\n";
            // Les SWF et les sons sont déjà compressés.
            if (gzip && f.toString().matches(".*\\.(js|wasm|html|xml|css)")) {
                byte[] b = COMPRESSED.computeIfAbsent(f, WebServer::compress);
                header(out, 200, contentType(f.toString()), b.length, cache,
                        new String[] {lastModified, "Content-Encoding: gzip\r\nVary: Accept-Encoding\r\n"});
                if (withBody) out.write(b);
            } else {
                header(out, 200, contentType(f.toString()), Files.size(f), cache, new String[] {lastModified});
                if (withBody) Files.copy(f, out);
            }
        }
        out.flush();
    }

    static byte[] compress(Path f) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (OutputStream gz = new GZIPOutputStream(b)) {
            Files.copy(f, gz);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return b.toByteArray();
    }

    static void proxyHttp(OutputStream out, String target, boolean withBody) throws IOException {
        byte[] b;
        int code;
        String contentType;
        try {
            HttpURLConnection c = (HttpURLConnection) URI.create("http://" + EMU_HOST + ":" + HTTP_PORT + target).toURL()
                    .openConnection();
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setInstanceFollowRedirects(false);
            code = c.getResponseCode();
            try (InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream()) {
                b = is == null ? new byte[0] : is.readAllBytes();
            }
            contentType = c.getContentType() == null ? contentType(target) : c.getContentType();
        } catch (IOException e) {
            log("Emu129 server unreachable at " + EMU_HOST + ":" + HTTP_PORT + ": " + e.getMessage());
            text(out, 502, "Emu129 server unreachable");
            return;
        }
        header(out, code, contentType, b.length);
        if (withBody) out.write(b);
        out.flush();
    }

    // ---------- WebSocket <-> TCP ----------

    static void webSocket(Socket s, InputStream rawIn, OutputStream out, Map<String, String> headers, String path)
            throws IOException {
        int port;
        switch (path) {
            case "/ws/login" -> port = LOGIN_PORT;
            case "/ws/game" -> port = GAME_PORT;
            default -> {
                text(out, 404, "not found");
                return;
            }
        }
        // Un autre site ouvert dans le même navigateur ne doit pas pouvoir utiliser ce relais.
        String origin = headers.get("origin");
        String key = headers.get("sec-websocket-key");
        if (key == null || origin == null || !origin.replaceFirst("^https?://", "").equalsIgnoreCase(headers.get("host"))) {
            text(out, 403, "origin refused");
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
                tcp.connect(new InetSocketAddress(EMU_HOST, port), TIMEOUT_MS);
            } catch (IOException e) {
                log("Emu129 server unreachable at " + EMU_HOST + ":" + port + ": " + e.getMessage());
                writeFrame(out, 0x8, new byte[0]);
                return;
            }
            tcp.setTcpNoDelay(true);
            s.setTcpNoDelay(true);
            InputStream fromServer = tcp.getInputStream();
            OutputStream toServer = tcp.getOutputStream();
            Thread.ofVirtual().start(() -> toBrowser(s, fromServer, out));
            toServer(new DataInputStream(rawIn), toServer, out);
        }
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
