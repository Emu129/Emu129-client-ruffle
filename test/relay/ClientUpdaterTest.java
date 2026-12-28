package relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

/** Mise à jour du client de bureau depuis un faux site : sa liste de fichiers et les fichiers eux-mêmes. */
@Timeout(30)
class ClientUpdaterTest {
    static final String EMPTY_HASH = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    @TempDir
    Path directory;
    Path client;
    HttpServer site;
    /** Fichiers du site, par chemin dans client/. */
    final Map<String, byte[]> remote = new LinkedHashMap<>();
    /** Texte de la liste, quand le test ne veut pas celle des fichiers du site. */
    volatile String manifest;
    volatile int manifestStatus = 200;
    volatile boolean compressed;
    final List<String> requests = new CopyOnWriteArrayList<>();
    ClientUpdater updater;

    @BeforeEach
    void start() throws IOException {
        Files.deleteIfExists(RelayTest.LOG_FILE);
        client = Files.createDirectories(directory.resolve("client"));
        site = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        site.createContext("/client-manifest.txt", exchange -> {
            requests.add("manifest " + exchange.getRequestHeaders().getFirst("Accept-Encoding"));
            byte[] body = (manifest != null ? manifest : manifestOf(remote)).getBytes(StandardCharsets.UTF_8);
            if (compressed) {
                ByteArrayOutputStream gzip = new ByteArrayOutputStream();
                try (GZIPOutputStream out = new GZIPOutputStream(gzip)) {
                    out.write(body);
                }
                body = gzip.toByteArray();
                exchange.getResponseHeaders().set("Content-Encoding", "GZIP");
            }
            exchange.sendResponseHeaders(manifestStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        site.createContext("/client/", exchange -> {
            requests.add(exchange.getRequestURI().getRawPath());
            byte[] body = remote.get(exchange.getRequestURI().getPath().substring("/client/".length()));
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                exchange.sendResponseHeaders(200, body.length == 0 ? -1 : body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        site.start();
        updater = new ClientUpdater("http://127.0.0.1:" + site.getAddress().getPort(), client, HttpClient.newHttpClient(),
                new RelayLog(RelayTest.LOG_FILE));
    }

    @AfterEach
    void stop() {
        site.stop(0);
    }

    // ---------- Mise à jour ----------

    @Test
    void missingAndChangedFilesAreReplaced() throws IOException {
        remote.put("loader.swf", "new loader".getBytes());
        remote.put("clips/a b.swf", "clip".getBytes());
        remote.put("data/same.txt", "same".getBytes());
        remote.put("data/empty.txt", new byte[0]);
        remote.put("config.xml", "site config".getBytes());
        write("loader.swf", "old loader");
        write("data/same.txt", "same");
        write("config.xml", "desktop config");
        write("server.txt", "home");
        write("extra.txt", "kept");
        // restes d'une mise à jour interrompue, dont un dossier là où un fichier doit arriver
        write(".update/loader.swf/old", "half");

        updater.update();

        assertEquals("new loader", read("loader.swf"));
        assertEquals("clip", read("clips/a b.swf"));
        assertEquals("same", read("data/same.txt"));
        assertEquals("", read("data/empty.txt"));
        assertEquals("desktop config", read("config.xml"));
        assertEquals("home", read("server.txt"));
        assertEquals("kept", read("extra.txt"));
        assertFalse(Files.exists(client.resolve(".update")));
        // seuls les fichiers différents sont téléchargés, et jamais ceux propres à la version de bureau
        assertEquals("manifest gzip", requests.get(0));
        assertEquals(List.of("/client/clips/a%20b.swf", "/client/data/empty.txt", "/client/loader.swf"),
                requests.stream().skip(1).sorted().toList());
        String log = RelayTest.log();
        assertTrue(log.contains("Client update: 3 files, 0 KiB"), log);
        assertTrue(log.contains("Client updated" + System.lineSeparator()), log);

        List<String> index = Files.readAllLines(client.resolve(".update-index"));
        assertEquals(4, index.size());
        assertEquals(sha256("new loader".getBytes()) + " 10 " + modified("loader.swf") + " loader.swf", index.get(0));
        assertEquals(sha256("clip".getBytes()) + " 4 " + modified("clips/a b.swf") + " clips/a b.swf", index.get(1));
    }

    @Test
    void upToDateClientDownloadsNothing() throws IOException {
        remote.put("loader.swf", "loader".getBytes());
        remote.put("modules/core.swf", "core".getBytes());
        write("loader.swf", "loader");
        write("modules/core.swf", "core");

        updater.update();

        assertEquals(List.of("manifest gzip"), requests);
        assertTrue(RelayTest.log().contains("Client up to date (2 files)"), RelayTest.log());
        assertFalse(RelayTest.log().contains("Client update:"), RelayTest.log());
        assertEquals(List.of(sha256("loader".getBytes()) + " 6 " + modified("loader.swf") + " loader.swf",
                sha256("core".getBytes()) + " 4 " + modified("modules/core.swf") + " modules/core.swf"),
                Files.readAllLines(client.resolve(".update-index")));
    }

    @Test
    void sizeOfTheUpdateIsLogged() throws IOException {
        remote.put("big.bin", new byte[5000]);
        remote.put("small.bin", new byte[1144]);
        updater.update();
        assertTrue(RelayTest.log().contains("Client update: 2 files, 6 KiB"), RelayTest.log());
        assertEquals(5000, Files.size(client.resolve("big.bin")));
    }

    @Test
    void compressedManifestIsRead() throws IOException {
        compressed = true;
        remote.put("loader.swf", "loader".getBytes());
        updater.update();
        assertEquals("loader", read("loader.swf"));
    }

    @Test
    void nothingChangesWhenOneFileIsWrong() throws IOException {
        remote.put("a.swf", "new a".getBytes());
        remote.put("b.swf", "new b".getBytes());
        write("a.swf", "old a");
        write("b.swf", "old b");
        // la liste annonce un autre contenu que celui servi pour b.swf
        manifest = sha256("new a".getBytes()) + " 5 a.swf\n" + sha256("expected b".getBytes()) + " 10 b.swf\n";

        updater.update();

        assertEquals("old a", read("a.swf"));
        assertEquals("old b", read("b.swf"));
        assertFalse(Files.exists(client.resolve(".update")));
        assertFalse(Files.exists(client.resolve(".update-index")));
        String log = RelayTest.log();
        assertTrue(log.contains("Client not updated, it starts as it is"), log);
        assertTrue(log.contains("Wrong content for b.swf"), log);
        assertFalse(log.contains("Client updated"), log);
    }

    @Test
    void nothingChangesWhenAFileIsMissingFromTheSite() throws IOException {
        manifest = sha256("ghost".getBytes()) + " 5 ghost.swf\n";
        updater.update();
        assertFalse(Files.exists(client.resolve("ghost.swf")));
        assertFalse(Files.exists(client.resolve(".update")));
        assertTrue(RelayTest.log().contains("404 for http://127.0.0.1:" + site.getAddress().getPort()
                + "/client/ghost.swf"), RelayTest.log());
    }

    @Test
    void clientStartsAsItIsWithoutTheSite() throws IOException {
        write("loader.swf", "loader");
        write(".update/old.swf", "half");
        site.stop(0);
        updater.update();
        assertEquals("loader", read("loader.swf"));
        assertFalse(Files.exists(client.resolve(".update")));
        assertTrue(RelayTest.log().contains("Client not updated, it starts as it is"), RelayTest.log());
    }

    // ---------- Liste du site ----------

    @Test
    void manifestIsReadLineByLine() throws Exception {
        String hash = "0123456789abcdef".repeat(4);
        manifest = hash + " 0 loader.swf\n\n" + EMPTY_HASH + " 123456789012 clips/a b c.swf\n" + hash
                + " 1 config.xml\n" + hash + " 2 server.txt\n   \n";
        assertEquals(List.of(new ClientUpdater.Entry(hash, 0, "loader.swf"),
                new ClientUpdater.Entry(EMPTY_HASH, 123_456_789_012L, "clips/a b c.swf")), updater.fetchManifest());
    }

    @Test
    void invalidManifestIsRefused() {
        String hash = "0123456789abcdef".repeat(4);
        Map<String, String> refused = new LinkedHashMap<>();
        refused.put(hash + " 12", "Invalid manifest line: " + hash + " 12");
        refused.put(hash.substring(1) + " 12 a.swf", "Invalid manifest line: " + hash.substring(1) + " 12 a.swf");
        refused.put(hash + "0 12 a.swf", "Invalid manifest line: " + hash + "0 12 a.swf");
        refused.put(hash.toUpperCase() + " 12 a.swf", "Invalid manifest line: " + hash.toUpperCase() + " 12 a.swf");
        refused.put(hash + " -1 a.swf", "Invalid manifest line: " + hash + " -1 a.swf");
        refused.put(hash + "  a.swf", "Invalid manifest line: " + hash + "  a.swf");
        refused.put(hash + " 1234567890123 a.swf", "Invalid manifest line: " + hash + " 1234567890123 a.swf");
        refused.put(hash + " 12 ../a.swf", "Path refused: ../a.swf");
        refused.put(hash + " 12 clips/../../a.swf", "Path refused: clips/../../a.swf");
        refused.put(hash + " 12 .update/a.swf", "Path refused: .update/a.swf");
        refused.put(hash + " 12 .", "Path refused: .");
        refused.put(hash + " 12 clips/..", "Path refused: clips/..");
        refused.put(hash + " 12 " + directory.resolve("outside.swf").toAbsolutePath(),
                "Path refused: " + directory.resolve("outside.swf").toAbsolutePath());
        refused.put("", "Empty manifest");
        refused.put("\n\n", "Empty manifest");
        refused.put(hash + " 12 config.xml\n" + hash + " 3 server.txt\n", "Empty manifest");
        refused.forEach((text, message) -> {
            manifest = text;
            IOException e = assertThrows(IOException.class, () -> updater.fetchManifest(), text);
            assertEquals(message, e.getMessage());
        });
    }

    @Test
    void missingManifestIsAnError() {
        manifestStatus = 404;
        manifest = EMPTY_HASH + " 0 loader.swf\n";
        IOException e = assertThrows(IOException.class, () -> updater.fetchManifest());
        assertEquals("404 for http://127.0.0.1:" + site.getAddress().getPort() + "/client-manifest.txt", e.getMessage());
    }

    @Test
    void pathsStayInsideTheClient() throws IOException {
        assertEquals(client.toAbsolutePath().resolve("clips/a.swf"), updater.resolve("clips/a.swf"));
        assertEquals(client.toAbsolutePath().resolve("a.swf"), updater.resolve("clips/../a.swf"));
        assertEquals(client.toAbsolutePath().resolve(".updates/a.swf"), updater.resolve(".updates/a.swf"));
        for (String path : new String[] {"..", "../client2/a.swf", ".update", ".update/a.swf", "", "clips/../.update/x"}) {
            IOException e = assertThrows(IOException.class, () -> updater.resolve(path), path);
            assertEquals("Path refused: " + path, e.getMessage());
        }
    }

    @Test
    void fileAddressIsEncoded() throws Exception {
        ClientUpdater other = new ClientUpdater("https://play.example.org:8443", client, HttpClient.newHttpClient(),
                new RelayLog(RelayTest.LOG_FILE));
        assertEquals("https://play.example.org:8443/client/clips/a%20b%C3%A9%25.swf",
                other.fileUri("clips/a bé%.swf").toASCIIString());
        ClientUpdater standard = new ClientUpdater("https://play.example.org", client, HttpClient.newHttpClient(),
                new RelayLog(RelayTest.LOG_FILE));
        assertEquals(URI.create("https://play.example.org/client/loader.swf"), standard.fileUri("loader.swf"));
    }

    // ---------- Empreintes ----------

    @Test
    void hashIsReadAgainOnlyWhenTheFileChanged() throws IOException {
        Map<String, ClientUpdater.Known> index = new HashMap<>();
        assertNull(updater.localHash("loader.swf", index));
        Files.createDirectories(client.resolve("folder"));
        assertNull(updater.localHash("folder", index));
        assertTrue(index.isEmpty());

        write("loader.swf", "loader");
        long modified = modified("loader.swf");
        assertEquals(sha256("loader".getBytes()), updater.localHash("loader.swf", index));
        assertEquals(Map.of("loader.swf", new ClientUpdater.Known(sha256("loader".getBytes()), 6, modified)), index);

        // même taille et même date : l'empreinte connue est gardée, sans relire le fichier
        index.put("loader.swf", new ClientUpdater.Known("known", 6, modified));
        assertEquals("known", updater.localHash("loader.swf", index));
        // autre taille, ou autre date : relue
        index.put("loader.swf", new ClientUpdater.Known("known", 7, modified));
        assertEquals(sha256("loader".getBytes()), updater.localHash("loader.swf", index));
        index.put("loader.swf", new ClientUpdater.Known("known", 6, modified + 1));
        assertEquals(sha256("loader".getBytes()), updater.localHash("loader.swf", index));
        assertEquals(new ClientUpdater.Known(sha256("loader".getBytes()), 6, modified), index.get("loader.swf"));
    }

    @Test
    void indexIsReadBackAndIgnoredWhenUnreadable() throws IOException {
        assertEquals(Map.of(), updater.readIndex());
        Files.writeString(client.resolve(".update-index"), "short line\nabc 6 1700000000000 loader.swf\n"
                + "def 4 5 clips/a b.swf\n");
        assertEquals(Map.of("loader.swf", new ClientUpdater.Known("abc", 6, 1_700_000_000_000L), "clips/a b.swf",
                new ClientUpdater.Known("def", 4, 5)), updater.readIndex());
        Files.writeString(client.resolve(".update-index"), "abc six 1700000000000 loader.swf\n");
        assertEquals(Map.of(), updater.readIndex());
    }

    @Test
    void indexAvoidsReadingUnchangedFilesAtTheNextStart() throws IOException {
        remote.put("loader.swf", "loader".getBytes());
        write("loader.swf", "loader");
        updater.update();
        // Même taille, même date, autre contenu : l'index dit que le fichier n'a pas changé.
        long modified = modified("loader.swf");
        Files.writeString(client.resolve("loader.swf"), "LOADER");
        Files.setLastModifiedTime(client.resolve("loader.swf"), FileTime.fromMillis(modified));
        updater.update();
        assertEquals("LOADER", read("loader.swf"));
        // Date changée : relu, donc remplacé.
        Files.setLastModifiedTime(client.resolve("loader.swf"), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
        updater.update();
        assertEquals("loader", read("loader.swf"));
    }

    @Test
    void indexOnlyKeepsTheFilesOfTheSite() throws IOException {
        write("loader.swf", "loader");
        Map<String, ClientUpdater.Known> index = new HashMap<>();
        index.put("removed.swf", new ClientUpdater.Known("old", 1, 2));
        updater.writeIndex(List.of(new ClientUpdater.Entry("x", 6, "loader.swf"),
                new ClientUpdater.Entry("y", 1, "absent.swf")), index);
        assertEquals(List.of(sha256("loader".getBytes()) + " 6 " + modified("loader.swf") + " loader.swf"),
                Files.readAllLines(client.resolve(".update-index")));
    }

    @Test
    void sha256OfAFile() throws IOException {
        write("empty", "");
        assertEquals(EMPTY_HASH, ClientUpdater.sha256(client.resolve("empty")));
        write("abc", "abc");
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                ClientUpdater.sha256(client.resolve("abc")));
        byte[] large = new byte[200_000];
        for (int i = 0; i < large.length; i++) large[i] = (byte) (i * 31);
        Files.write(client.resolve("large"), large);
        assertEquals(sha256(large), ClientUpdater.sha256(client.resolve("large")));
        assertThrows(IOException.class, () -> ClientUpdater.sha256(client.resolve("missing")));
    }

    @Test
    void deleteTreeRemovesEverything() throws IOException {
        ClientUpdater.deleteTree(client.resolve("missing"));
        write("tree/a/b/c.txt", "c");
        write("tree/d.txt", "d");
        write("kept.txt", "kept");
        ClientUpdater.deleteTree(client.resolve("tree"));
        assertFalse(Files.exists(client.resolve("tree")));
        assertEquals("kept", read("kept.txt"));
    }

    @Test
    void progressWithoutScreenOnlyCounts() {
        try (ClientUpdater.Progress progress = ClientUpdater.Progress.open(0, new RelayLog(RelayTest.LOG_FILE))) {
            progress.advance(10);
        }
    }

    @Test
    void localFilesAndFoldersHaveTheirNames() {
        assertEquals(java.util.Set.of("config.xml", "server.txt"), ClientUpdater.LOCAL_FILES);
        assertEquals(".update", ClientUpdater.STAGING);
        assertEquals(".update-index", ClientUpdater.INDEX);
    }

    // ---------- Outils ----------

    static String manifestOf(Map<String, byte[]> files) {
        List<String> lines = new ArrayList<>();
        files.forEach((path, content) -> lines.add(sha256(content) + " " + content.length + " " + path + "\n"));
        return String.join("", lines);
    }

    void write(String path, String content) throws IOException {
        Path file = client.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    String read(String path) throws IOException {
        return Files.readString(client.resolve(path));
    }

    long modified(String path) throws IOException {
        return Files.getLastModifiedTime(client.resolve(path)).toMillis();
    }

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
