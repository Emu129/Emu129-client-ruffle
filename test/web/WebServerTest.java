package web;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPInputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

/** Le serveur de la page, interrogé comme le font un navigateur, un client de bureau et l'Uplauncher. */
@Timeout(30)
class WebServerTest {
    static final Instant INDEX_DATE = Instant.parse("2026-01-02T03:04:05Z");
    static final Instant LOADER_DATE = Instant.parse("2026-03-04T05:06:07Z");
    static final Instant CORE_DATE = Instant.parse("2026-02-03T04:05:06Z");
    static final String SCRIPT = "console.log('ruffle');".repeat(50);

    static final TrustedProxies NO_PROXY = TrustedProxies.parse("");

    @TempDir
    Path directory;
    Path site;
    ServerSocket listener;
    Settings settings;
    /** Version que le serveur annonce au départ : celle du fichier le plus récent, loader.swf. */
    static final String VERSION = Long.toString(LOADER_DATE.toEpochMilli(), 36);
    /** Faux serveur Emu129 : port de connexion ou de jeu, et port HTTP du lang. */
    ServerSocket emu;
    /** Port de jeu d'un second serveur. */
    ServerSocket secondGame;
    HttpServer lang;
    final List<String> langRequests = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws IOException {
        site = directory.resolve("site");
        write("index.html", "<!doctype html><title>Dofus</title>", INDEX_DATE);
        write("client/loader.swf", "loader", LOADER_DATE);
        write("client/modules/core.swf", "core!", CORE_DATE);
        write("client/a b.txt", "space", INDEX_DATE);
        write("client/a+b.txt", "plus", INDEX_DATE);
        write("ruffle/ruffle.js", SCRIPT, INDEX_DATE);
        write("ruffle/core.wasm", "wasm", INDEX_DATE);
        Files.writeString(directory.resolve("secret.txt"), "secret");

        emu = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        secondGame = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        lang = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        lang.createContext("/dofus/", exchange -> {
            langRequests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("/redirect")) {
                exchange.getResponseHeaders().set("Location", "/dofus/lang/versions_fr.txt");
                exchange.sendResponseHeaders(302, -1);
            } else if (path.endsWith("/nobody")) {
                exchange.sendResponseHeaders(404, -1);
            } else if (path.endsWith("/refused")) {
                byte[] body = "bad request".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(400, body.length);
                exchange.getResponseBody().write(body);
            } else if (path.endsWith("/untyped.xml")) {
                byte[] body = "<lang/>".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } else if (path.endsWith("/missing")) {
                byte[] body = "no such file".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/plain");
                exchange.sendResponseHeaders(404, body.length);
                exchange.getResponseBody().write(body);
            } else {
                byte[] body = "&f=fr,1".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/x-lang");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        lang.start();

        settings = new Settings("127.0.0.1", emu.getLocalPort(),
                List.of(new GameServer("127.0.0.1", emu.getLocalPort()),
                        new GameServer("localhost", secondGame.getLocalPort())),
                lang.getAddress().getPort(), "game.test", "127.0.0.1", 8000, NO_PROXY);
        listener = serve(site);
    }

    @AfterEach
    void stop() throws IOException {
        listener.close();
        emu.close();
        secondGame.close();
        lang.stop(0);
    }

    // ---------- Réglages ----------

    @Test
    void settingsHaveDefaults() {
        Settings settings = Settings.from(name -> null);
        assertEquals(new Settings("127.0.0.1", 450, List.of(new GameServer("127.0.0.1", 5555)), 8080, "127.0.0.1", "127.0.0.1", 8000, NO_PROXY), settings);
    }

    @Test
    void settingsComeFromTheEnvironment() {
        Map<String, String> environment = Map.of("EMU_HOST", " emu-server ", "EMU_LOGIN_PORT", "1", "EMU_GAME_PORT",
                "65535, other-game:5556", "EMU_HTTP_PORT", "81", "EMU_PUBLIC_ADDRESS", "play.example.org", "BIND_ADDRESS", "0.0.0.0",
                "PORT", "9000", "TRUSTED_PROXIES", "10.0.1.0/24, 192.0.2.1");
        assertEquals(new Settings("emu-server", 1, List.of(new GameServer("emu-server", 65_535),
                        new GameServer("other-game", 5556)), 81, "play.example.org", "0.0.0.0", 9000,
                        TrustedProxies.parse("10.0.1.0/24,192.0.2.1")),
                Settings.from(environment::get));
    }

    @Test
    void blankSettingKeepsItsDefault() {
        assertEquals(450, Settings.from(name -> "  ").loginPort());
        assertEquals("127.0.0.1", Settings.from(name -> "").emuHost());
    }

    @Test
    void invalidSettingsAreRefusedWithTheirName() {
        for (String value : new String[] {"0", "65536", "123456", "12a", "-1", "5555,", ",5555", "5555,0", "5555;5556", "5555,5555",
                "a:5555,b:5555", ":5555", "a:", "a:b:5555", "a/b:5555"}) {
            Map<String, String> environment = Map.of("EMU_GAME_PORT", value);
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> Settings.from(environment::get), value);
            assertEquals("EMU_GAME_PORT is invalid: " + value, e.getMessage());
        }
        for (String value : new String[] {"a b", "host/path", "\"quoted\"", "h:1"}) {
            Map<String, String> environment = Map.of("EMU_PUBLIC_ADDRESS", value);
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> Settings.from(environment::get), value);
            assertEquals("EMU_PUBLIC_ADDRESS is invalid: " + value, e.getMessage());
        }
        for (String value : new String[] {"traefik", "10.0.1.0/33", "10.0.1.0/-1", "10.0.1.0/", "10.0.1.0/24/8", "10.0.1.4,"}) {
            Map<String, String> environment = Map.of("TRUSTED_PROXIES", value);
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> Settings.from(environment::get), value);
            assertEquals("TRUSTED_PROXIES is invalid: " + value, e.getMessage());
        }
    }

    @Test
    void directoryWithoutIndexIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new WebServer(directory, settings));
        assertEquals("index.html missing from " + directory.toAbsolutePath().normalize(), e.getMessage());
    }

    @Test
    void versionIsTheLatestDateOfTheRebuiltFiles() throws IOException {
        assertEquals(VERSION, new StaticFiles(site).version());
        Files.delete(site.resolve("client/loader.swf"));
        assertEquals(Long.toString(CORE_DATE.toEpochMilli(), 36), new StaticFiles(site).version());
        Files.delete(site.resolve("client/modules/core.swf"));
        assertEquals(Long.toString(INDEX_DATE.toEpochMilli(), 36), new StaticFiles(site).version());
    }

    @Test
    void twoServersRunInTheSameProcess() throws IOException {
        get("/client-manifest.txt");
        get("/ruffle/ruffle.js", "Accept-Encoding: gzip");
        Path other = directory.resolve("other");
        Files.createDirectories(other.resolve("client"));
        Files.createDirectories(other.resolve("ruffle"));
        Files.writeString(other.resolve("index.html"), "other");
        Files.writeString(other.resolve("client/only.txt"), "only");
        Files.writeString(other.resolve("ruffle/ruffle.js"), "other script");
        ServerSocket first = listener;
        try (ServerSocket second = serve(other)) {
            listener = second;
            assertEquals("other", get("/").text());
            assertEquals(sha256("only".getBytes()) + " 4 only.txt\n", get("/client-manifest.txt").text());
            assertEquals("other script", new String(gunzip(get("/ruffle/ruffle.js", "Accept-Encoding: gzip").body)));
        } finally {
            listener = first;
        }
        assertEquals("loader", get("/client/loader.swf").text());
        assertEquals(SCRIPT, new String(gunzip(get("/ruffle/ruffle.js", "Accept-Encoding: gzip").body)));
    }

    // ---------- Fichiers ----------

    @Test
    void servesTheIndexForADirectory() throws IOException {
        Response response = get("/");
        assertEquals("HTTP/1.1 200 OK", response.status);
        assertEquals("<!doctype html><title>Dofus</title>", response.text());
        assertEquals("text/html; charset=utf-8", response.header("content-type"));
        assertEquals("no-cache", response.header("cache-control"));
        assertEquals("nosniff", response.header("x-content-type-options"));
        assertEquals("Fri, 2 Jan 2026 03:04:05 GMT", response.header("last-modified"));
        assertNull(response.header("content-encoding"));
    }

    @Test
    void headAnswersWithoutBody() throws IOException {
        try (Socket socket = connect()) {
            send(socket, "HEAD /client/loader.swf HTTP/1.1\r\nHost: x\r\n\r\nGET /client/a%20b.txt HTTP/1.1\r\n\r\n");
            Response head = readResponse(socket.getInputStream(), false);
            assertEquals("HTTP/1.1 200 OK", head.status);
            assertEquals("6", head.header("content-length"));
            assertEquals("application/x-shockwave-flash", head.header("content-type"));
            // La réponse suivante arrive juste après les en-têtes : aucun corps n'a été envoyé pour HEAD.
            Response next = readResponse(socket.getInputStream(), true);
            assertEquals("HTTP/1.1 200 OK", next.status);
            assertEquals("space", next.text());
        }
    }

    @Test
    void headErrorsHaveNoBodyEither() throws IOException {
        lang.stop(0);
        PrintStream standardOutput = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream()));
        try (Socket socket = connect()) {
            send(socket, "HEAD /nothing.txt HTTP/1.1\r\n\r\nHEAD /game/client.tar HTTP/1.1\r\n\r\n"
                    + "HEAD /dofus/lang/x.txt HTTP/1.1\r\n\r\nGET /client/loader.swf HTTP/1.1\r\n\r\n");
            Response missing = readResponse(socket.getInputStream(), false);
            assertEquals("HTTP/1.1 404 Error", missing.status);
            assertEquals("9", missing.header("content-length"));
            assertEquals("HTTP/1.1 404 Error", readResponse(socket.getInputStream(), false).status);
            assertEquals("HTTP/1.1 502 Error", readResponse(socket.getInputStream(), false).status);
            Response next = readResponse(socket.getInputStream(), true);
            assertEquals("HTTP/1.1 200 OK", next.status);
            assertEquals("loader", next.text());
        } finally {
            System.setOut(standardOutput);
        }
    }

    @Test
    void otherMethodsAreRefusedAndTheConnectionClosed() throws IOException {
        try (Socket socket = connect()) {
            send(socket, "POST / HTTP/1.1\r\nContent-Length: 0\r\n\r\n");
            Response response = readResponse(socket.getInputStream(), true);
            assertEquals("HTTP/1.1 405 Error", response.status);
            assertEquals("method not allowed", response.text());
            assertEquals("text/plain; charset=utf-8", response.header("content-type"));
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void requestWithoutPathIsRefused() throws IOException {
        try (Socket socket = connect()) {
            send(socket, "GET\r\n\r\n");
            assertEquals("HTTP/1.1 405 Error", readResponse(socket.getInputStream(), true).status);
        }
    }

    @Test
    void requestWithoutProtocolVersionIsAnswered() throws IOException {
        try (Socket socket = connect()) {
            send(socket, "GET /client/loader.swf\r\n\r\n");
            assertEquals("loader", readResponse(socket.getInputStream(), true).text());
        }
    }

    @Test
    void emptyRequestClosesTheConnection() throws IOException {
        try (Socket socket = connect()) {
            send(socket, "\r\n");
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void unknownFilesDirectoriesAndPathsOutsideTheSiteAreNotFound() throws IOException {
        for (String path : new String[] {"/nothing.txt", "/client", "/../secret.txt", "/client/../../secret.txt",
                "/%2e%2e/secret.txt", "/\0"}) {
            Response response = get(path);
            assertEquals("HTTP/1.1 404 Error", response.status, path);
            assertEquals("not found", response.text(), path);
        }
    }

    @Test
    void pathsAreDecodedAndPlusIsKept() throws IOException {
        assertEquals("space", get("/client/a%20b.txt").text());
        assertEquals("plus", get("/client/a+b.txt").text());
        assertEquals("loader", get("/client/loader.swf?nocache=1").text());
    }

    @Test
    void versionedPathsAndWasmAreKeptByTheBrowser() throws IOException {
        String kept = "public, max-age=31536000, immutable";
        Response versioned = get("/v/" + VERSION + "/client/loader.swf");
        assertEquals("loader", versioned.text());
        assertEquals(kept, versioned.header("cache-control"));
        assertEquals(kept, get("/ruffle/core.wasm").header("cache-control"));
        assertEquals("application/wasm", get("/ruffle/core.wasm").header("content-type"));
        assertEquals("no-cache", get("/client/loader.swf").header("cache-control"));
        // Une autre version que celle en cours n'est pas une adresse du site.
        assertEquals("HTTP/1.1 404 Error", get("/v/old/client/loader.swf").status);
    }

    @Test
    void unchangedFileIsNotSentAgain() throws IOException {
        Response unchanged = getRaw("GET /client/loader.swf HTTP/1.1\r\nIf-Modified-Since: Wed, 4 Mar 2026 05:06:07 GMT\r\n"
                + "Connection: close\r\n\r\n", false);
        assertEquals("HTTP/1.1 304 Not Modified", unchanged.status);
        assertEquals("no-cache", unchanged.header("cache-control"));
        assertEquals("Wed, 4 Mar 2026 05:06:07 GMT", unchanged.header("last-modified"));
        assertEquals(0, unchanged.body.length);

        Response changed = get("/client/loader.swf", "If-Modified-Since: Wed, 4 Mar 2026 05:06:06 GMT");
        assertEquals("HTTP/1.1 200 OK", changed.status);
        assertEquals("loader", changed.text());

        Response versioned = getRaw("GET /v/" + VERSION + "/client/loader.swf HTTP/1.1\r\n"
                + "If-Modified-Since: Wed, 4 Mar 2026 05:06:07 GMT\r\nConnection: close\r\n\r\n", false);
        assertEquals("public, max-age=31536000, immutable", versioned.header("cache-control"));
    }

    @Test
    void textFilesAreCompressedForABrowserThatAcceptsIt() throws IOException {
        Response compressed = get("/ruffle/ruffle.js", "Accept-Encoding: br, gzip");
        assertEquals("gzip", compressed.header("content-encoding"));
        assertEquals("Accept-Encoding", compressed.header("vary"));
        assertEquals("text/javascript; charset=utf-8", compressed.header("content-type"));
        assertEquals("Fri, 2 Jan 2026 03:04:05 GMT", compressed.header("last-modified"));
        assertTrue(compressed.body.length < SCRIPT.length());
        assertEquals(SCRIPT, new String(gunzip(compressed.body), StandardCharsets.UTF_8));

        Response plain = get("/ruffle/ruffle.js");
        assertNull(plain.header("content-encoding"));
        assertEquals(SCRIPT, plain.text());

        // Les SWF sont déjà compressés.
        Response swf = get("/client/loader.swf", "Accept-Encoding: gzip");
        assertNull(swf.header("content-encoding"));
        assertEquals("loader", swf.text());

        try (Socket socket = connect()) {
            send(socket, "HEAD /ruffle/ruffle.js HTTP/1.1\r\nAccept-Encoding: gzip\r\nConnection: close\r\n\r\n");
            Response head = readResponse(socket.getInputStream(), false);
            assertEquals(String.valueOf(compressed.body.length), head.header("content-length"));
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void contentTypeFollowsTheExtension() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("index.html", "text/html; charset=utf-8");
        expected.put("ruffle.JS", "text/javascript; charset=utf-8");
        expected.put("core.wasm", "application/wasm");
        expected.put("a.b.swf", "application/x-shockwave-flash");
        expected.put("config.xml", "text/xml");
        expected.put("style.css", "text/css");
        expected.put("dofus.ico", "image/x-icon");
        expected.put("dofus.png", "image/png");
        expected.put("41.webp", "image/webp");
        expected.put("files.txt", "text/plain");
        expected.put("manifest.json", "application/json");
        expected.put("ruffle.js.map", "application/json");
        expected.put("relay.tar.gz", "application/octet-stream");
        expected.put("noextension", "application/octet-stream");
        expected.forEach((name, type) -> assertEquals(type, Http.contentType(name), name));
    }

    @Test
    void settingsScriptGivesTheGameAddressAndTheVersion() throws IOException {
        Response response = get("/settings.js");
        assertEquals("window.settings = { gameAddress: \"game.test\", gamePorts: [" + emu.getLocalPort() + ", "
                + secondGame.getLocalPort() + "], version: \""
                + VERSION + "\" };\n", response.text());
        assertEquals("text/javascript; charset=utf-8", response.header("content-type"));
        assertEquals("no-cache", response.header("cache-control"));
    }

    // ---------- Connexion ----------

    @Test
    void connectionIsKeptUntilTheBrowserAsksToCloseIt() throws IOException {
        try (Socket socket = connect()) {
            send(socket, "GET /client/loader.swf HTTP/1.1\r\n\r\n");
            assertEquals("loader", readResponse(socket.getInputStream(), true).text());
            send(socket, "GET /settings.js HTTP/1.1\r\n\r\n");
            assertEquals("HTTP/1.1 200 OK", readResponse(socket.getInputStream(), true).status);
            send(socket, "GET /client/loader.swf HTTP/1.1\r\nconnection: Close\r\n\r\n");
            assertEquals("loader", readResponse(socket.getInputStream(), true).text());
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void tooManyHeadersCloseTheConnection() throws IOException {
        StringBuilder accepted = new StringBuilder("GET /client/loader.swf HTTP/1.1\r\n");
        for (int i = 0; i < 100; i++) accepted.append("X-").append(i).append(": 1\r\n");
        try (Socket socket = connect()) {
            send(socket, accepted + "\r\n");
            assertEquals("loader", readResponse(socket.getInputStream(), true).text());
        }
        try (Socket socket = connect()) {
            send(socket, accepted + "X-100: 1\r\n\r\n");
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void headerWithoutNameIsIgnored() throws IOException {
        try (Socket socket = connect()) {
            send(socket, "GET /client/loader.swf HTTP/1.1\r\n: gzip\r\nno colon\r\nConnection : close\r\n\r\n");
            assertEquals("loader", readResponse(socket.getInputStream(), true).text());
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void readLineStopsAtTheEndOfLine() throws IOException {
        InputStream in = new ByteArrayInputStream("first\r\nsecond\n\nlast".getBytes(StandardCharsets.ISO_8859_1));
        assertEquals("first", Http.readLine(in));
        assertEquals("second", Http.readLine(in));
        assertEquals("", Http.readLine(in));
        assertEquals("last", Http.readLine(in));
        assertNull(Http.readLine(in));
    }

    @Test
    void tooLongLineIsRefused() throws IOException {
        byte[] longest = new byte[Http.MAX_LINE + 1];
        Arrays.fill(longest, (byte) 'a');
        longest[Http.MAX_LINE] = '\n';
        assertEquals(Http.MAX_LINE, Http.readLine(new ByteArrayInputStream(longest)).length());
        longest[Http.MAX_LINE] = 'a';
        IOException e = assertThrows(IOException.class, () -> Http.readLine(new ByteArrayInputStream(longest)));
        assertEquals("line too long", e.getMessage());
    }

    // ---------- Liste des fichiers et archive ----------

    @Test
    void manifestListsEveryClientFileWithItsHash() throws IOException {
        String expected = sha256("space".getBytes()) + " 5 a b.txt\n"
                + sha256("plus".getBytes()) + " 4 a+b.txt\n"
                + sha256("loader".getBytes()) + " 6 loader.swf\n"
                + sha256("core!".getBytes()) + " 5 modules/core.swf\n";
        Response plain = get("/client-manifest.txt");
        assertEquals("HTTP/1.1 200 OK", plain.status);
        assertEquals(expected, plain.text());
        assertEquals("text/plain; charset=utf-8", plain.header("content-type"));
        assertNull(plain.header("content-encoding"));

        Response compressed = get("/client-manifest.txt", "Accept-Encoding: gzip");
        assertEquals("gzip", compressed.header("content-encoding"));
        assertEquals("Accept-Encoding", compressed.header("vary"));
        assertEquals(expected, new String(gunzip(compressed.body), StandardCharsets.UTF_8));

        // Calculée une seule fois : un fichier ajouté ensuite n'y est pas.
        write("client/new.txt", "new", INDEX_DATE);
        assertEquals(expected, get("/client-manifest.txt").text());

        try (Socket socket = connect()) {
            send(socket, "HEAD /client-manifest.txt HTTP/1.1\r\nConnection: close\r\n\r\n");
            Response head = readResponse(socket.getInputStream(), false);
            assertEquals(String.valueOf(expected.length()), head.header("content-length"));
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void archiveIsMissingWithoutItsList() throws IOException {
        assertEquals("HTTP/1.1 404 Error", get("/game/client.tar").status);
    }

    @Test
    void archiveHoldsEveryListedFile() throws IOException {
        byte[] big = new byte[600];
        Arrays.fill(big, (byte) 7);
        Files.write(site.resolve("client/big.bin"), big);
        byte[] block = new byte[512];
        Arrays.fill(block, (byte) 9);
        Files.write(site.resolve("client/block.bin"), block);
        write("game/files.txt", "x 6 loader.swf\nx 600 big.bin\nx 512 block.bin\nx 5 a b.txt\n", INDEX_DATE);

        Response response = get("/game/client.tar");
        assertEquals("HTTP/1.1 200 OK", response.status);
        assertEquals("application/x-tar", response.header("content-type"));
        assertEquals("bytes", response.header("accept-ranges"));
        assertEquals("no", response.header("x-accel-buffering"));
        assertNull(response.header("content-range"));
        // en-tête + contenu complété à 512 pour chaque fichier, puis deux blocs vides
        assertEquals(1024 + 512 + 1024 + 1024 + 1024 + 1024, response.body.length);
        Map<String, byte[]> files = untar(response.body);
        assertEquals(List.of("loader.swf", "big.bin", "block.bin", "a b.txt"), List.copyOf(files.keySet()));
        assertArrayEquals("loader".getBytes(), files.get("loader.swf"));
        assertArrayEquals(big, files.get("big.bin"));
        assertArrayEquals(block, files.get("block.bin"));
        assertArrayEquals("space".getBytes(), files.get("a b.txt"));

        try (Socket socket = connect()) {
            send(socket, "HEAD /game/client.tar HTTP/1.1\r\nConnection: close\r\n\r\n");
            Response head = readResponse(socket.getInputStream(), false);
            assertEquals(String.valueOf(response.body.length), head.header("content-length"));
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void interruptedArchiveResumesAtTheStartOfAFile() throws IOException {
        write("game/files.txt", "x 6 loader.swf\nx 5 modules/core.swf\nx 5 a b.txt\n", INDEX_DATE);
        byte[] whole = get("/game/client.tar").body;
        assertEquals(3 * 1024 + 1024, whole.length);

        Response resumed = get("/game/client.tar", "Range: bytes=1024-");
        assertEquals("HTTP/1.1 206 OK", resumed.status);
        assertEquals("bytes 1024-4095/4096", resumed.header("content-range"));
        assertArrayEquals(Arrays.copyOfRange(whole, 1024, whole.length), resumed.body);
        assertEquals(List.of("modules/core.swf", "a b.txt"), List.copyOf(untar(resumed.body).keySet()));

        Response last = get("/game/client.tar", "Range: bytes=2048-");
        assertEquals(List.of("a b.txt"), List.copyOf(untar(last.body).keySet()));

        // Ailleurs qu'au début d'un fichier, ou sous une autre forme : archive entière.
        for (String range : new String[] {"bytes=1000-", "bytes=1024-2047", "bytes=0-", "bytes=3072-", "bytes=4096-"}) {
            Response full = get("/game/client.tar", "Range: " + range);
            assertEquals("HTTP/1.1 200 OK", full.status, range);
            assertNull(full.header("content-range"), range);
            assertArrayEquals(whole, full.body, range);
        }
    }

    @Test
    void rangeStartReadsOnlyAnOpenRange() {
        assertEquals(0, ClientArchive.rangeStart(null));
        assertEquals(1024, ClientArchive.rangeStart("bytes=1024-"));
        assertEquals(7, ClientArchive.rangeStart("bytes=7-"));
        assertEquals(123_456_789_012_345L, ClientArchive.rangeStart("bytes=123456789012345-"));
        assertEquals(0, ClientArchive.rangeStart("bytes=1234567890123456-"));
        assertEquals(0, ClientArchive.rangeStart("bytes=10-20"));
        assertEquals(0, ClientArchive.rangeStart("bytes=-10"));
        assertEquals(0, ClientArchive.rangeStart("items=10-"));
    }

    @Test
    void tarPaddingCompletesTheLastBlock() {
        assertEquals(0, ClientArchive.tarPadding(0));
        assertEquals(511, ClientArchive.tarPadding(1));
        assertEquals(1, ClientArchive.tarPadding(511));
        assertEquals(0, ClientArchive.tarPadding(512));
        assertEquals(511, ClientArchive.tarPadding(513));
        assertEquals(0, ClientArchive.tarPadding(1L << 40));
    }

    @Test
    void tarHeaderIsAUstarHeader() throws IOException {
        byte[] header = ClientArchive.tarHeader("clips/é.swf", 0x1234567);
        assertEquals(512, header.length);
        assertEquals("clips/é.swf", new String(header, 0, 12, StandardCharsets.UTF_8));
        assertEquals(0, header[12]);
        assertEquals("0000644\0", field(header, 100, 8));
        assertEquals("0000000\0", field(header, 108, 8));
        assertEquals("0000000\0", field(header, 116, 8));
        assertEquals("00110642547\0", field(header, 124, 12));
        assertEquals("00000000000\0", field(header, 136, 12));
        assertEquals('0', header[156]);
        assertEquals("ustar\00000", field(header, 257, 8));
        int sum = 0;
        for (int i = 0; i < header.length; i++) sum += i >= 148 && i < 156 ? ' ' : header[i] & 0xff;
        assertEquals(String.format("%06o\0 ", sum), field(header, 148, 8));
    }

    @Test
    void tarHeaderRefusesAPathLongerThanItsField() throws IOException {
        String longest = "d/".repeat(48) + "é.s";    // 100 octets en UTF-8
        assertEquals(100, longest.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(longest, new String(ClientArchive.tarHeader(longest, 1), 0, 100, StandardCharsets.UTF_8));
        IOException e = assertThrows(IOException.class, () -> ClientArchive.tarHeader(longest + "f", 1));
        assertEquals("path too long for the archive: " + longest + "f", e.getMessage());
    }

    // ---------- Lang ----------

    @Test
    void langRequestsGoToTheGameServer() throws IOException {
        Response response = get("/dofus/lang/versions_fr.txt?wtf=1%202");
        assertEquals("HTTP/1.1 200 OK", response.status);
        assertEquals("&f=fr,1", response.text());
        assertEquals("text/x-lang", response.header("content-type"));
        assertEquals("no-cache", response.header("cache-control"));
        assertEquals(List.of("GET /dofus/lang/versions_fr.txt?wtf=1%202"), langRequests);
    }

    @Test
    void langErrorsAndRedirectsAreGivenAsTheyAre() throws IOException {
        Response missing = get("/dofus/lang/missing");
        assertEquals("HTTP/1.1 404 Error", missing.status);
        assertEquals("no such file", missing.text());
        Response refused = get("/dofus/lang/refused");
        assertEquals("HTTP/1.1 400 Error", refused.status);
        assertEquals("bad request", refused.text());
        Response nobody = get("/dofus/lang/nobody");
        assertEquals("HTTP/1.1 404 Error", nobody.status);
        assertEquals(0, nobody.body.length);
        Response redirect = get("/dofus/lang/redirect");
        assertEquals("HTTP/1.1 302 OK", redirect.status);
        assertEquals(0, redirect.body.length);
        assertEquals(1, langRequests.stream().filter(request -> request.contains("redirect")).count());
        assertEquals(0, langRequests.stream().filter(request -> request.contains("versions")).count());
    }

    @Test
    void langFileWithoutTypeGetsTheOneOfItsExtension() throws IOException {
        Response response = get("/dofus/lang/untyped.xml");
        assertEquals("<lang/>", response.text());
        assertEquals("text/xml", response.header("content-type"));
    }

    @Test
    void langHeadHasNoBody() throws IOException {
        try (Socket socket = connect()) {
            send(socket, "HEAD /dofus/lang/versions_fr.txt HTTP/1.1\r\nConnection: close\r\n\r\n");
            Response head = readResponse(socket.getInputStream(), false);
            assertEquals("7", head.header("content-length"));
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void langPathCannotLeaveItsFolder() throws IOException {
        assertEquals("HTTP/1.1 404 Error", get("/dofus/../admin").status);
        assertEquals("HTTP/1.1 404 Error", get("/dofus/%2e%2e/admin").status);
        assertEquals("HTTP/1.1 404 Error", get("/dofus").status);
        assertEquals(List.of(), langRequests);
    }

    @Test
    void unreachableGameServerIsABadGateway() throws IOException {
        lang.stop(0);
        PrintStream standardOutput = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        System.setOut(new PrintStream(output, true));
        try {
            Response response = get("/dofus/lang/versions_fr.txt");
            assertEquals("HTTP/1.1 502 Error", response.status);
            assertEquals("Emu129 server unreachable", response.text());
        } finally {
            System.setOut(standardOutput);
        }
        assertTrue(output.toString().matches("\\d\\d:\\d\\d(:\\d\\d)? Emu129 server unreachable at 127\\.0\\.0\\.1:"
                + lang.getAddress().getPort() + ": .+\\R"), output.toString());
    }

    // ---------- WebSocket ----------

    @Test
    void acceptKeyFollowsTheWebSocketStandard() throws IOException {
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocketRelay.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="));
    }

    @Test
    void webSocketRelaysBothWays() throws IOException {
        try (Socket browser = connect()) {
            Response handshake = upgrade(browser, "/ws/login", "Sec-WebSocket-Protocol: binary, base64");
            assertEquals("HTTP/1.1 101 Switching Protocols", handshake.status);
            assertEquals("websocket", handshake.header("upgrade"));
            assertEquals("Upgrade", handshake.header("connection"));
            assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", handshake.header("sec-websocket-accept"));
            assertEquals("binary", handshake.header("sec-websocket-protocol"));
            try (Socket game = acceptPlayer(emu)) {
                game.getOutputStream().write("HCkey\0".getBytes());
                assertArrayEquals(new byte[] {(byte) 0x82, 6, 'H', 'C', 'k', 'e', 'y', 0}, browser.getInputStream().readNBytes(8));

                browser.getOutputStream().write(masked(0x82, "1.29.1\n\0".getBytes()));
                assertArrayEquals("1.29.1\n\0".getBytes(), game.getInputStream().readNBytes(8));
                // texte et suite de message : relayés aussi
                browser.getOutputStream().write(masked(0x01, "Af".getBytes()));
                browser.getOutputStream().write(masked(0x80, "\0".getBytes()));
                assertArrayEquals("Af\0".getBytes(), game.getInputStream().readNBytes(3));

                // ping : pong avec le même contenu, rien pour le serveur de jeu
                browser.getOutputStream().write(masked(0x89, "hi".getBytes()));
                assertArrayEquals(new byte[] {(byte) 0x8A, 2, 'h', 'i'}, browser.getInputStream().readNBytes(4));
                // pong du navigateur : ignoré
                browser.getOutputStream().write(masked(0x8A, "zz".getBytes()));

                byte[] medium = filled(300, 'm');
                browser.getOutputStream().write(masked(0x82, medium));
                assertArrayEquals(medium, game.getInputStream().readNBytes(300));
                byte[] large = filled(70_000, 'l');
                browser.getOutputStream().write(masked(0x82, large));
                assertArrayEquals(large, game.getInputStream().readNBytes(70_000));

                // fermeture par le navigateur : la connexion au serveur de jeu se ferme
                browser.getOutputStream().write(masked(0x88, new byte[0]));
                assertEquals(-1, game.getInputStream().read());
            }
        }
    }

    @Test
    void theServerLearnsTheAddressOfThePlayerBeforeAnythingElse() throws IOException {
        assertEquals("PROXY TCP4 127.0.0.1 0.0.0.0 0 " + emu.getLocalPort(), announcedFor());
        // Personne n'est de confiance : l'adresse écrite par le joueur ne compte pas.
        assertEquals("PROXY TCP4 127.0.0.1 0.0.0.0 0 " + emu.getLocalPort(), announcedFor("X-Forwarded-For: 192.0.2.214"));

        listener.close();
        settings = new Settings(settings.emuHost(), settings.loginPort(), settings.gameServers(), settings.httpPort(),
                settings.gameAddress(), settings.bindAddress(), settings.port(), TrustedProxies.parse("127.0.0.1"));
        listener = serve(site);
        assertEquals("PROXY TCP4 192.0.2.214 0.0.0.0 0 " + emu.getLocalPort(), announcedFor("X-Forwarded-For: 192.0.2.214"));
        assertEquals("PROXY TCP6 2001:db8:0:0:0:0:0:7a :: 0 " + emu.getLocalPort(), announcedFor("X-Forwarded-For: 2001:db8::7a"));
    }

    String announcedFor(String... headers) throws IOException {
        emu.setSoTimeout(10_000);
        try (Socket browser = connect()) {
            upgrade(browser, "/ws/login", headers);
            try (Socket game = emu.accept()) {
                game.setSoTimeout(10_000);
                return Http.readLine(game.getInputStream());
            }
        }
    }

    @Test
    void thePlayerIsTheFirstAddressThatIsNotOneOfOurProxies() {
        TrustedProxies proxies = TrustedProxies.parse("10.0.1.0/24,172.16.0.0/12,2001:db8::/32");
        // site, puis Traefik, puis le joueur ; ce que le joueur a écrit avant est ignoré
        assertEquals("192.0.2.214", player(proxies, "10.0.1.7", "203.0.113.9, 192.0.2.214, 10.0.1.3"));
        assertEquals("192.0.2.214", player(proxies, "172.31.0.2", "192.0.2.214"));
        assertEquals("2001:db9:0:0:0:0:0:1", player(proxies, "2001:db8::5", "2001:db9::1"));
        // connexion directe : l'en-tête est inventé
        assertEquals("10.0.2.7", player(proxies, "10.0.2.7", "192.0.2.214"));
        assertEquals("172.32.0.2", player(proxies, "172.32.0.2", "192.0.2.214"));
        assertEquals("172.128.0.2", player(proxies, "172.128.0.2", "192.0.2.214"));
        // rien d'exploitable : l'adresse la plus proche du joueur qu'on connaisse
        assertEquals("10.0.1.7", player(proxies, "10.0.1.7", null));
        assertEquals("10.0.1.7", player(proxies, "10.0.1.7", ""));
        assertEquals("10.0.1.3", player(proxies, "10.0.1.7", "192.0.2.214, unknown, 10.0.1.3"));
        assertEquals("10.0.1.4", player(proxies, "10.0.1.7", "10.0.1.4"));
        assertEquals("10.0.1.7", player(TrustedProxies.parse(" "), "10.0.1.7", "192.0.2.214"));
        assertEquals("192.0.2.214", player(TrustedProxies.parse("0.0.0.0/0"), "10.0.1.7", "192.0.2.214"));
    }

    static String player(TrustedProxies proxies, String peer, String forwardedFor) {
        return proxies.playerAddress(InetAddress.ofLiteral(peer), forwardedFor).getHostAddress();
    }

    @Test
    void webSocketClosesWhenTheGameServerCloses() throws IOException {
        try (Socket browser = connect()) {
            Response handshake = upgrade(browser, "/ws/game");
            assertNull(handshake.header("sec-websocket-protocol"));
            emu.accept().close();
            assertArrayEquals(new byte[] {(byte) 0x88, 0}, browser.getInputStream().readNBytes(2));
            assertEquals(-1, browser.getInputStream().read());
        }
    }

    @Test
    void webSocketClosesWhenTheGameServerIsUnreachable() throws IOException {
        emu.close();
        PrintStream standardOutput = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        System.setOut(new PrintStream(output, true));
        try (Socket browser = connect()) {
            assertEquals("HTTP/1.1 101 Switching Protocols", upgrade(browser, "/ws/game").status);
            assertArrayEquals(new byte[] {(byte) 0x88, 0}, browser.getInputStream().readNBytes(2));
            assertEquals(-1, browser.getInputStream().read());
        } finally {
            System.setOut(standardOutput);
        }
        assertTrue(output.toString().contains(" Emu129 server unreachable at 127.0.0.1:" + emu.getLocalPort() + ": "),
                output.toString());
    }

    @Test
    void playerEntersTwoGameServersOneAfterTheOther() throws IOException {
        assertGameServer("/ws/game/" + emu.getLocalPort(), emu);
        assertGameServer("/ws/game/" + secondGame.getLocalPort(), secondGame);
        // une version de bureau d'avant les serveurs multiples n'en connaît qu'un
        assertGameServer("/ws/game", emu);
    }

    void assertGameServer(String path, ServerSocket expected) throws IOException {
        expected.setSoTimeout(10_000);
        try (Socket browser = connect()) {
            assertEquals("HTTP/1.1 101 Switching Protocols", upgrade(browser, path).status);
            try (Socket game = acceptPlayer(expected)) {
                game.getOutputStream().write("HG\0".getBytes());
                assertArrayEquals(new byte[] {(byte) 0x82, 3, 'H', 'G', 0}, browser.getInputStream().readNBytes(5));
                browser.getOutputStream().write(masked(0x82, "ATticket\n\0".getBytes()));
                assertArrayEquals("ATticket\n\0".getBytes(), game.getInputStream().readNBytes(10));
            }
        }
    }

    @Test
    void webSocketOnlyOpensOnTheDeclaredServers() throws IOException {
        // le port HTTP du serveur existe bien, mais ce n'est pas un serveur de jeu
        int http = lang.getAddress().getPort();
        for (String path : List.of("/ws/admin", "/ws/game/" + http, "/ws/game/", "/ws/game/0" + emu.getLocalPort(),
                "/ws/game/" + emu.getLocalPort() + "/", "/ws/game/example.org:" + emu.getLocalPort(), "/ws/login/1")) {
            try (Socket browser = connect()) {
                assertEquals("HTTP/1.1 404 Error", upgrade(browser, path).status, path);
                assertEquals(-1, browser.getInputStream().read());
            }
        }
    }

    @Test
    void webSocketFromAnotherSiteIsRefused() throws IOException {
        String[] refused = {
            "Host: play.test\r\nOrigin: https://evil.test\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n",
            "Host: play.test\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n",
            "Host: play.test\r\nOrigin: https://play.test\r\n",
            "Origin: https://play.test\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n",
            "Host: play.test\r\nOrigin: ftp://play.test\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n",
        };
        for (String headers : refused) {
            try (Socket browser = connect()) {
                send(browser, "GET /ws/login HTTP/1.1\r\nUpgrade: WebSocket\r\n" + headers + "\r\n");
                Response response = readResponse(browser.getInputStream(), true);
                assertEquals("HTTP/1.1 403 Error", response.status, headers);
                assertEquals("origin refused", response.text());
                assertEquals(-1, browser.getInputStream().read());
            }
        }
        for (String origin : new String[] {"http://PLAY.test", "https://play.test"}) {
            try (Socket browser = connect()) {
                send(browser, "GET /ws/login HTTP/1.1\r\nUpgrade: websocket\r\nHost: play.test\r\nOrigin: " + origin
                        + "\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n");
                assertEquals("HTTP/1.1 101 Switching Protocols", readResponse(browser.getInputStream(), false).status);
                emu.accept().close();
            }
        }
    }

    @Test
    void unmaskedOrTooLargeFramesCloseTheRelay() throws IOException {
        byte[] unmasked = {(byte) 0x82, 2, 'h', 'i'};
        ByteArrayOutputStream tooLarge = new ByteArrayOutputStream();
        tooLarge.write(new byte[] {(byte) 0x82, (byte) 0xff, 0, 0, 0, 0, 0, 0x10, 0, 1});
        ByteArrayOutputStream negative = new ByteArrayOutputStream();
        negative.write(new byte[] {(byte) 0x82, (byte) 0xff, (byte) 0x80, 0, 0, 0, 0, 0, 0, 1});
        for (byte[] frame : new byte[][] {unmasked, tooLarge.toByteArray(), negative.toByteArray()}) {
            ByteArrayOutputStream toServer = new ByteArrayOutputStream();
            IOException e = assertThrows(IOException.class, () -> WebSocketRelay.toServer(
                    new DataInputStream(new ByteArrayInputStream(frame)), toServer, new ByteArrayOutputStream()));
            assertEquals("frame refused", e.getMessage());
            assertEquals(0, toServer.size());
        }
        try (Socket browser = connect()) {
            upgrade(browser, "/ws/game");
            try (Socket game = acceptPlayer(emu)) {
                browser.getOutputStream().write(unmasked);
                assertEquals(-1, game.getInputStream().read());
            }
        }
    }

    @Test
    void largestFrameIsAccepted() throws IOException {
        byte[] largest = filled(WebSocketRelay.MAX_FRAME, 'x');
        ByteArrayOutputStream toServer = new ByteArrayOutputStream();
        WebSocketRelay.toServer(new DataInputStream(new ByteArrayInputStream(masked(0x82, largest))), toServer,
                new ByteArrayOutputStream());
        assertArrayEquals(largest, toServer.toByteArray());
    }

    @Test
    void truncatedFrameIsAnError() {
        byte[] frame = masked(0x82, "hello".getBytes());
        for (int length = 1; length < frame.length; length++) {
            byte[] truncated = Arrays.copyOf(frame, length);
            assertThrows(EOFException.class, () -> WebSocketRelay.toServer(
                    new DataInputStream(new ByteArrayInputStream(truncated)), new ByteArrayOutputStream(),
                    new ByteArrayOutputStream()), "length " + length);
        }
    }

    @Test
    void controlFramesNeverReachTheGameServer() throws IOException {
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        frames.write(masked(0x89, "p".getBytes()));     // ping
        frames.write(masked(0x8A, "q".getBytes()));     // pong
        frames.write(masked(0x83, "r".getBytes()));     // code réservé
        frames.write(masked(0x02, "da".getBytes()));    // début d'un message en deux trames
        frames.write(masked(0x82, new byte[0]));        // trame vide
        frames.write(masked(0x00, "t".getBytes()));     // suite, pas encore la fin
        frames.write(masked(0x80, "a".getBytes()));     // fin
        frames.write(masked(0x88, "bye".getBytes()));   // fermeture
        frames.write(masked(0x82, "late".getBytes()));
        ByteArrayOutputStream gameServer = new ByteArrayOutputStream();
        // Le serveur de jeu reçoit chaque trame tout de suite, sans attendre la suivante.
        OutputStream toServer = new BufferedOutputStream(gameServer, 1024);
        ByteArrayOutputStream toBrowser = new ByteArrayOutputStream();
        WebSocketRelay.toServer(new DataInputStream(new ByteArrayInputStream(frames.toByteArray())), toServer, toBrowser);
        assertEquals("data", gameServer.toString());
        assertArrayEquals(new byte[] {(byte) 0x8A, 1, 'p'}, toBrowser.toByteArray());
    }

    @Test
    void framesCarryTheirLengthOnOneThreeOrNineBytes() throws IOException {
        assertArrayEquals(new byte[] {(byte) 0x82, 0}, frame(0x2, 0));
        assertArrayEquals(new byte[] {(byte) 0x88, 0}, frame(0x8, 0));
        assertArrayEquals(new byte[] {(byte) 0x82, 125}, Arrays.copyOf(frame(0x2, 125), 2));
        assertEquals(127, frame(0x2, 125).length);
        assertArrayEquals(new byte[] {(byte) 0x82, 126, 0, 126}, Arrays.copyOf(frame(0x2, 126), 4));
        assertEquals(130, frame(0x2, 126).length);
        assertArrayEquals(new byte[] {(byte) 0x82, 126, 1, 44}, Arrays.copyOf(frame(0x2, 300), 4));
        assertArrayEquals(new byte[] {(byte) 0x82, 126, (byte) 0xff, (byte) 0xff}, Arrays.copyOf(frame(0x2, 65_535), 4));
        assertEquals(65_539, frame(0x2, 65_535).length);
        assertArrayEquals(new byte[] {(byte) 0x82, 127, 0, 0, 0, 0, 0, 1, 0, 0}, Arrays.copyOf(frame(0x2, 65_536), 10));
        assertEquals(65_546, frame(0x2, 65_536).length);
        assertArrayEquals(new byte[] {(byte) 0x82, 127, 0, 0, 0, 0, 0, 1, 0x11, 0x70}, Arrays.copyOf(frame(0x2, 70_000), 10));
        byte[] content = frame(0x2, 3);
        assertArrayEquals(new byte[] {(byte) 0x82, 3, 'f', 'f', 'f'}, content);
    }

    @Test
    void gameServerDataReachesTheBrowserInFrames() throws IOException {
        try (Socket browser = connect()) {
            upgrade(browser, "/ws/game");
            try (Socket game = acceptPlayer(emu)) {
                byte[] medium = filled(300, 'm');
                game.getOutputStream().write(medium);
                DataInputStream in = new DataInputStream(browser.getInputStream());
                int received = 0;
                while (received < 300) {
                    assertEquals(0x82, in.readUnsignedByte());
                    int length = in.readUnsignedByte();
                    if (length == 126) length = in.readUnsignedShort();
                    assertArrayEquals(Arrays.copyOf(medium, length), in.readNBytes(length));
                    received += length;
                }
                assertEquals(300, received);
            }
        }
    }

    // ---------- Outils ----------

    /** Lance un serveur pour ce dossier, sur un port libre ; il s'arrête quand l'écoute se ferme. */
    ServerSocket serve(Path root) throws IOException {
        WebServer server = new WebServer(root, settings);
        ServerSocket opened = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread.ofVirtual().start(() -> {
            try {
                server.serve(opened);
            } catch (IOException e) {
                // écoute fermée à la fin du test
            }
        });
        return opened;
    }

    static byte[] frame(int code, int length) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        WebSocketRelay.writeFrame(out, code, filled(length, 'f'));
        return out.toByteArray();
    }

    static byte[] filled(int length, char value) {
        byte[] data = new byte[length];
        Arrays.fill(data, (byte) value);
        return data;
    }

    /** Trame envoyée par un navigateur : masquée, avec un masque qui change chaque octet. */
    static byte[] masked(int first, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(first);
        if (data.length < 126) out.write(0x80 | data.length);
        else if (data.length < 65_536) {
            out.write(0x80 | 126);
            out.write(data.length >> 8);
            out.write(data.length);
        } else {
            out.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) out.write((int) ((long) data.length >> (8 * i)));
        }
        byte[] mask = {0x11, 0x22, 0x33, 0x44};
        out.writeBytes(mask);
        for (int i = 0; i < data.length; i++) out.write(data[i] ^ mask[i % 4]);
        return out.toByteArray();
    }

    /** La connexion du relais au serveur, une fois lue la ligne qui annonce le joueur. */
    static Socket acceptPlayer(ServerSocket server) throws IOException {
        Socket game = server.accept();
        assertTrue(Http.readLine(game.getInputStream()).startsWith("PROXY TCP4 127.0.0.1 "));
        return game;
    }

    Response upgrade(Socket browser, String path, String... headers) throws IOException {
        send(browser, "GET " + path + " HTTP/1.1\r\nHost: play.test\r\nOrigin: https://play.test\r\nUpgrade: websocket\r\n"
                + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" + String.join("", Arrays.stream(headers)
                        .map(header -> header + "\r\n").toList()) + "\r\n");
        Response response = readResponse(browser.getInputStream(), false);
        if (!response.status.contains("101")) {
            response = new Response(response.status, response.headers,
                    browser.getInputStream().readNBytes(Integer.parseInt(response.header("content-length"))));
        }
        return response;
    }

    record Response(String status, Map<String, String> headers, byte[] body) {
        String header(String name) {
            return headers.get(name);
        }

        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    Socket connect() throws IOException {
        Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), listener.getLocalPort());
        socket.setSoTimeout(10_000);
        return socket;
    }

    static void send(Socket socket, String request) throws IOException {
        socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
        socket.getOutputStream().flush();
    }

    Response get(String path, String... headers) throws IOException {
        StringBuilder request = new StringBuilder("GET " + path + " HTTP/1.1\r\nHost: play.test\r\n");
        for (String header : headers) request.append(header).append("\r\n");
        return getRaw(request + "Connection: close\r\n\r\n", true);
    }

    /** Envoie la requête, lit la réponse, et vérifie que le serveur ferme ensuite la connexion sans rien ajouter. */
    Response getRaw(String request, boolean withBody) throws IOException {
        try (Socket socket = connect()) {
            send(socket, request);
            Response response = readResponse(socket.getInputStream(), withBody);
            assertEquals(-1, socket.getInputStream().read(), "nothing after the response");
            return response;
        }
    }

    static Response readResponse(InputStream in, boolean withBody) throws IOException {
        String status = Http.readLine(in);
        Map<String, String> headers = new HashMap<>();
        String line;
        while (!(line = Http.readLine(in)).isEmpty()) {
            int colon = line.indexOf(':');
            assertNull(headers.put(line.substring(0, colon).toLowerCase(), line.substring(colon + 1).trim()), line);
        }
        byte[] body = new byte[0];
        if (withBody && headers.containsKey("content-length")) {
            body = in.readNBytes(Integer.parseInt(headers.get("content-length")));
            assertEquals(headers.get("content-length"), String.valueOf(body.length), "whole body received");
        }
        return new Response(status, headers, body);
    }

    void write(String name, String content, Instant date) throws IOException {
        Path file = site.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        Files.setLastModifiedTime(file, FileTime.from(date));
    }

    static byte[] gunzip(byte[] data) throws IOException {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
            return in.readAllBytes();
        }
    }

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String field(byte[] header, int start, int length) {
        return new String(header, start, length, StandardCharsets.ISO_8859_1);
    }

    /** Lit une archive comme tar : nom, taille en octal, contenu complété à 512 octets, deux blocs vides à la fin. */
    static Map<String, byte[]> untar(byte[] archive) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        int position = 0;
        while (true) {
            byte[] header = Arrays.copyOfRange(archive, position, position + 512);
            if (header[0] == 0) break;
            String name = field(header, 0, 100);
            name = new String(header, 0, name.indexOf('\0'), StandardCharsets.UTF_8);
            int size = Integer.parseInt(field(header, 124, 11), 8);
            files.put(name, Arrays.copyOfRange(archive, position + 512, position + 512 + size));
            position += 512 + (size + 511) / 512 * 512;
            for (int i = 512 + size; i < 512 + (size + 511) / 512 * 512; i++) {
                assertEquals(0, archive[position - (512 + (size + 511) / 512 * 512) + i], "padding of " + name);
            }
        }
        assertArrayEquals(new byte[1024], Arrays.copyOfRange(archive, position, archive.length), "two empty blocks");
        return files;
    }
}
