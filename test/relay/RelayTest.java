package relay;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.net.BindException;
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
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

/** Le relais du client de bureau, entre un faux client (connexions TCP) et un faux site (WebSocket et HTTP). */
@Timeout(30)
class RelayTest {
    final HttpClient siteClient = HttpClient.newHttpClient();

    @TempDir
    Path directory;
    FakeSite site;
    RelayLog relayLog;
    RelayServer relay;
    RelayServer.Listeners listeners;

    @BeforeEach
    void start() throws IOException {
        startLog();
        relayLog = new RelayLog(RelayLog.defaultFile());
        site = new FakeSite();
        relay = relayTo(site.address());
    }

    @AfterEach
    void stop() throws IOException {
        if (listeners != null) listeners.close();
        site.close();
    }

    // ---------- Adresse du serveur de jeu ----------

    @Test
    void gameServerAddressIsReplacedByTheRelay() throws IOException {
        // le port annoncé, plus 10000 : on voit aussi que le relais l'a bien lu
        GameAddressRewriter rewriter = new GameAddressRewriter((port, ticket) -> port + 10_000);
        assertEquals("AYK127.0.0.1:15555;1234567", rewriter.rewrite("AXK7?000001bwZ1234567"));
        assertEquals("AYK127.0.0.1:15556;t", rewriter.rewrite("AXK7?000001bw0t"));
        assertEquals("AYK127.0.0.1:75535;t", rewriter.rewrite("AXK7?000001p__t"));
        assertEquals("AYK127.0.0.1:15555;abc", rewriter.rewrite("AYK10.0.0.8:5555;abc"));
        assertEquals("AYK127.0.0.1:10443;a;b", rewriter.rewrite("AYKgame.example.org:443;a;b"));
    }

    @Test
    void otherMessagesAreLeftAsTheyAre() throws IOException {
        for (String message : new String[] {"", "HC", "AXK", "AXK7?000001aSN", "AXEf", "AlK0", "BAYK1:2;3", "xAXK7?000001aSN123",
            "AXK7?000001a!N123", "AYK10.0.0.8;abc", "AYK10.0.0.8:port;abc"}) {
            assertSame(message, new GameAddressRewriter((port, ticket) -> 15555).rewrite(message));
        }
    }

    // ---------- Cadence ----------

    @Test
    void ruffleRunsAtSixtyFramesPerSecondWithTheRemasteredPack() throws IOException {
        List<String> command = List.of("ruffle", "--save-directory", directory.toString(), "loader.swf");
        List<String> expected = List.of("ruffle", "--save-directory", directory.toString(), "--frame-rate", "60",
                "-Pframerate60=true", "loader.swf");
        // pas encore de réglages
        assertEquals(expected, FrameRate.withFrameRate(command));
        writeOptions("\0\277TCSO\0AssetsPack\2\0\nremastered\0");
        assertEquals(expected, FrameRate.withFrameRate(command));
        writeOptions("\0\277TCSO\0AssetsPack\2\0\7classic\0");
        assertSame(command, FrameRate.withFrameRate(command));
        Files.delete(directory.resolve("127.0.0.1/client/loader.swf/ANKOPTIONSSO.sol"));
        assertEquals(List.of("--save-directory", directory.toString(), "--frame-rate", "60", "-Pframerate60=true",
                "loader.swf"), FrameRate.withFrameRate(List.of("--save-directory", directory.toString(), "loader.swf")));
    }

    @Test
    void commandWithoutSaveDirectoryIsLeftAsItIs() {
        for (List<String> command : List.of(List.of("flashplayer", "loader.swf"),
                List.of("ruffle", "loader.swf", "--save-directory"),
                List.of("ruffle", "--save-directory", directory.toString()), List.<String>of())) {
            assertSame(command, FrameRate.withFrameRate(command));
        }
    }

    @Test
    void classicPackIsReadRightAfterItsKey() throws IOException {
        Path options = directory.resolve("options.sol");
        assertFalse(FrameRate.isClassicPack(options));
        Files.write(options, "AssetsPack\2\0\7classic".getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(FrameRate.isClassicPack(options));
        // exactement à la limite : la valeur finit au 24e caractère après le début de la clé
        Files.write(options, "xAssetsPack1234567classic".getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(FrameRate.isClassicPack(options));
        Files.write(options, "xAssetsPack12345678classic".getBytes(StandardCharsets.ISO_8859_1));
        assertFalse(FrameRate.isClassicPack(options));
        Files.write(options, "classic AssetsPack\2\0\nremastered".getBytes(StandardCharsets.ISO_8859_1));
        assertFalse(FrameRate.isClassicPack(options));
        Files.write(options, "AssetsPac\2\0\7classic".getBytes(StandardCharsets.ISO_8859_1));
        assertFalse(FrameRate.isClassicPack(options));
        Files.write(options, "AssetsPack".getBytes(StandardCharsets.ISO_8859_1));
        assertFalse(FrameRate.isClassicPack(options));
    }

    void writeOptions(String content) throws IOException {
        Path options = directory.resolve("127.0.0.1/client/loader.swf/ANKOPTIONSSO.sol");
        Files.createDirectories(options.getParent());
        Files.write(options, content.getBytes(StandardCharsets.ISO_8859_1));
    }

    // ---------- Relais ----------

    @Test
    void loginGoesThroughTheRelayAndAnnouncesTheRelayAsGameServer() throws Exception {
        listeners = relay.start(0, 0, 0);
        try (Socket client = connect(listeners.login())) {
            FakeSite.Connection remote = site.nextConnection();
            assertEquals("/ws/login", remote.path);
            assertEquals(site.address(), remote.headers.get("origin"));

            remote.send("HCabcdef\0");
            assertEquals("HCabcdef\0", read(client, 9));
            client.getOutputStream().write("1.29.1\nuser\n#1pass\0".getBytes());
            assertEquals("1.29.1\nuser\n#1pass\0", new String(remote.receive()));

            // un message en deux morceaux, puis deux messages dans la même trame
            remote.send("AXK7?0000");
            remote.send("01aSN7654321\0Ad");
            String relayPort = "AYK127.0.0.1:" + listeners.game().getLocalPort();
            assertEquals(relayPort + ";7654321\0", read(client, relayPort.length() + 9));
            remote.send("pseudo\0AYK10.0.0.8:2855;éà\0");
            assertEquals("Adpseudo\0" + relayPort + ";éà\0", read(client, 9 + relayPort.length() + 6));

            // le serveur ferme : le client est déconnecté
            remote.close();
            assertEquals(-1, client.getInputStream().read());
        }
    }

    @Test
    void gameGoesThroughTheRelayUnchanged() throws Exception {
        listeners = relay.start(0, 0, 0);
        try (Socket client = connect(listeners.game())) {
            // un ticket que le relais n'a pas vu passer : le premier serveur de jeu du site
            FakeSite.Connection remote = enter(client, "unknown", "/ws/game");
            // sur le port de jeu, rien n'est réécrit ni attendu jusqu'à la fin du message
            remote.send("AXK7?000001aSN7654321");
            assertEquals("AXK7?000001aSN7654321", read(client, 21));
            byte[] large = new byte[60_000];
            for (int i = 0; i < large.length; i++) large[i] = (byte) i;
            remote.send(large);
            assertArrayEquals(large, client.getInputStream().readNBytes(large.length));
            client.getOutputStream().write(large);
            ByteBuffer received = ByteBuffer.allocate(large.length);
            while (received.hasRemaining()) received.put(remote.receive());
            assertArrayEquals(large, received.array());

            // le client ferme : la connexion au site se ferme aussi
            client.close();
            assertNull(remote.receive());
        }
    }

    @Test
    void everyGameServerIsReachedThroughTheSamePort() throws Exception {
        // L'Uplauncher n'autorise le jeu qu'à joindre ce port-là (EMU129-419).
        listeners = relay.start(0, 0, 0);
        choose("AXK7?000001bwZfirst\0", "first");
        assertEntered("first", "/ws/game/5555");
        choose("AYK10.0.0.8:5556;second\0", "second");
        assertEntered("second", "/ws/game/5556");
        choose("AYK10.0.0.8:5555;again\0", "again");
        assertEntered("again", "/ws/game/5555");
        // un message fini par un octet nul seul compte aussi
        choose("AYK10.0.0.8:5556;short\0", "short");
        try (Socket client = connect(listeners.game())) {
            assertEquals("HG\0", read(client, 3));
            client.getOutputStream().write("ATshort\0".getBytes());
            assertEquals("/ws/game/5556", site.nextConnection().path);
        }
        // un ticket ne sert qu'une fois
        assertEntered("second", "/ws/game");

        listeners.close();
        assertRefused(listeners.game().getLocalPort());
        assertFalse(log().contains("Port closed"), log());
    }

    @Test
    void twoWindowsEnterDifferentServersAtTheSameTime() throws Exception {
        listeners = relay.start(0, 0, 0);
        choose("AYK10.0.0.8:5555;one\0", "one");
        choose("AYK10.0.0.8:5556;two\0", "two");
        // dans l'autre ordre que celui des annonces
        assertEntered("two", "/ws/game/5556");
        assertEntered("one", "/ws/game/5555");
    }

    @Test
    void ticketWaitsForTheGreetingOfTheServer() throws Exception {
        listeners = relay.start(0, 0, 0);
        try (Socket client = connect(listeners.game())) {
            assertEquals("HG\0", read(client, 3));
            client.getOutputStream().write("ATticket\n\0".getBytes());
            FakeSite.Connection remote = site.nextConnection();
            CompletableFuture<byte[]> received = new CompletableFuture<>();
            Thread.ofVirtual().start(() -> {
                try {
                    received.complete(remote.receive());
                } catch (IOException e) {
                    received.completeExceptionally(e);
                }
            });
            assertThrows(TimeoutException.class, () -> received.get(300, TimeUnit.MILLISECONDS));
            // le salut en deux morceaux, suivi d'un autre message : seul ce dernier arrive au client
            remote.send("HG");
            remote.send("\0ATK0\0");
            assertEquals("ATticket\n", new String(received.get(5, TimeUnit.SECONDS)));
            assertEquals("ATK0\0", read(client, 5));
        }
    }

    @Test
    void clientThatLeavesWithoutTicketReachesNoServer() throws Exception {
        listeners = relay.start(0, 0, 0);
        try (Socket client = connect(listeners.game())) {
            assertEquals("HG\0", read(client, 3));
            client.getOutputStream().write("ATcut".getBytes());
            client.shutdownOutput();
            assertEquals(-1, client.getInputStream().read());
        }
        assertTrue(site.hasNoConnection());
    }

    @Test
    void serverThatClosesBeforeItsGreetingDisconnectsTheClient() throws Exception {
        listeners = relay.start(0, 0, 0);
        try (Socket client = connect(listeners.game())) {
            assertEquals("HG\0", read(client, 3));
            client.getOutputStream().write("ATticket\0".getBytes());
            site.nextConnection().close();
            assertEquals(-1, client.getInputStream().read());
        }
    }

    @Test
    void firstMessageOfTheClientHasALimit() throws Exception {
        listeners = relay.start(0, 0, 0);
        try (Socket client = connect(listeners.game())) {
            assertEquals("HG\0", read(client, 3));
            client.getOutputStream().write("x".repeat(1024).getBytes());
            FakeSite.Connection remote = site.nextConnection();
            assertEquals("/ws/game", remote.path);
            remote.send("HG\0");
            assertEquals("x".repeat(1024), new String(remote.receive()));
        }
    }

    /** Joue la connexion jusqu'au choix du serveur : le client reçoit toujours le même port local. */
    void choose(String announcement, String ticket) throws Exception {
        try (Socket client = connect(listeners.login())) {
            FakeSite.Connection remote = site.nextConnection();
            assertEquals("/ws/login", remote.path);
            remote.send(announcement);
            StringBuilder received = new StringBuilder();
            for (int c; (c = client.getInputStream().read()) > 0;) received.append((char) c);
            assertEquals("AYK127.0.0.1:" + listeners.game().getLocalPort() + ";" + ticket, received.toString());
        }
    }

    void assertEntered(String ticket, String path) throws Exception {
        try (Socket client = connect(listeners.game())) {
            enter(client, ticket, path);
        }
    }

    /** Présente ce ticket comme le client, et vérifie quel serveur de jeu le reçoit. */
    FakeSite.Connection enter(Socket client, String ticket, String path) throws Exception {
        assertEquals("HG\0", read(client, 3));
        client.getOutputStream().write(("AT" + ticket + "\n\0").getBytes());
        FakeSite.Connection remote = site.nextConnection();
        assertEquals(path, remote.path);
        remote.send("HG\0");
        assertEquals("AT" + ticket + "\n", new String(remote.receive()));
        assertEquals("\0", new String(remote.receive()));
        remote.send("ATK0\0");
        assertEquals("ATK0\0", read(client, 5));
        return remote;
    }

    @Test
    void severalClientsHaveTheirOwnConnection() throws Exception {
        listeners = relay.start(0, 0, 0);
        try (Socket first = connect(listeners.game())) {
            FakeSite.Connection firstRemote = enter(first, "1", "/ws/game");
            try (Socket second = connect(listeners.game())) {
                FakeSite.Connection secondRemote = enter(second, "2", "/ws/game");
                secondRemote.send("second");
                firstRemote.send("first");
                assertEquals("first", read(first, 5));
                assertEquals("second", read(second, 6));
            }
        }
    }

    @Test
    void twoRelaysRunInTheSameProcess() throws Exception {
        // chacun a son site et son journal : rien n'est partagé entre eux
        Path otherFile = directory.resolve("other.log");
        listeners = relay.start(0, 0, 0);
        try (FakeSite otherSite = new FakeSite();
                RelayServer.Listeners other = new RelayServer(otherSite.address(), siteClient, new RelayLog(otherFile))
                        .start(0, 0, 0);
                Socket client = connect(listeners.login());
                Socket otherClient = connect(other.login())) {
            site.nextConnection().send("first\0");
            otherSite.nextConnection().send("other\0");
            assertEquals("first\0", read(client, 6));
            assertEquals("other\0", read(otherClient, 6));
            otherSite.answering = false;
            try (Socket refused = connect(other.login())) {
                assertEquals(-1, refused.getInputStream().read());
            }
            for (int i = 0; i < 100 && !Files.exists(otherFile); i++) Thread.sleep(50);
            assertTrue(Files.readString(otherFile).contains("Cannot connect to " + otherSite.address() + "/ws/login"));
            assertFalse(log().contains("Cannot connect"), log());
        }
    }

    @Test
    void unreachableSiteClosesTheClientAndIsLogged() throws Exception {
        listeners = relay.start(0, 0, 0);
        site.answering = false;
        try (Socket client = connect(listeners.login())) {
            assertEquals(-1, client.getInputStream().read());
        }
        assertTrue(site.hasNoConnection());
        assertTrue(waitForLog("Cannot connect to " + site.address() + "/ws/login"), log());
    }

    @Test
    void theLogTellsWhenTheGameLeaves() throws Exception {
        listeners = relay.start(0, 0, 0);
        try (Socket client = connect(listeners.login())) {
            assertEquals("/ws/login", site.nextConnection().path);
            assertTrue(waitForLog("Connected to /ws/login"), log());
            assertFalse(log().contains("End of"), log());
        }
        assertTrue(waitForLog("End of /ws/login after 0 s"), log());
        assertTrue(log().contains("The game closed its connection to /ws/login"), log());
        assertFalse(log().contains("The server closed"), log());
        assertFalse(log().contains("Cannot"), log());
    }

    @Test
    void aLogThatGrewTooBigIsSetAsideWhenTheRelayStarts() throws Exception {
        Path file = directory.resolve("relay.log");
        Path old = directory.resolve("relay.log.old");
        RelayLog log = new RelayLog(file);
        log.startRun();
        assertFalse(Files.exists(old));

        Files.write(file, new byte[RelayLog.MAX_SIZE]);
        log.startRun();
        assertFalse(Files.exists(old));

        Files.write(old, new byte[1]);
        Files.write(file, new byte[RelayLog.MAX_SIZE + 1]);
        log.startRun();
        assertFalse(Files.exists(file));
        assertEquals(RelayLog.MAX_SIZE + 1, Files.size(old));
    }

    @Test
    void allPortsOrNone() throws IOException {
        try (ServerSocket taken = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            int login = freePort();
            int game = freePort();
            assertThrows(BindException.class, () -> relay.start(taken.getLocalPort(), game, 0));
            assertThrows(BindException.class, () -> relay.start(login, taken.getLocalPort(), 0));
            assertThrows(BindException.class, () -> relay.start(login, game, taken.getLocalPort()));
            // les ports ouverts avant l'échec sont libérés
            new ServerSocket(login, 5, InetAddress.getByName("127.0.0.1")).close();
            new ServerSocket(game, 5, InetAddress.getByName("127.0.0.1")).close();
        }
    }

    @Test
    void portsListenOnlyOnThisComputer() throws IOException {
        listeners = relay.start(0, 0, 0);
        assertTrue(listeners.login().getInetAddress().isLoopbackAddress());
        assertTrue(listeners.game().getInetAddress().isLoopbackAddress());
        assertTrue(listeners.http().getAddress().getAddress().isLoopbackAddress());
        assertEquals(14500, RelayServer.LOGIN_PORT);
        assertEquals(15555, RelayServer.GAME_PORT);
        assertEquals(18080, RelayServer.HTTP_PORT);
    }

    @Test
    void closedListenersRefuseConnections() throws Exception {
        RelayServer.Listeners closed = relay.start(0, 0, 0);
        int login = closed.login().getLocalPort();
        int game = closed.game().getLocalPort();
        int http = closed.http().getAddress().getPort();
        closed.close();
        for (int port : new int[] {login, game, http}) assertRefused(port);
        // fermé par le relais lui-même : rien dans le journal
        Thread.sleep(200);
        assertFalse(log().contains("Port closed"), log());
    }

    // ---------- Programme ----------

    @Test
    void wrongArgumentsShowTheUsage() throws Exception {
        // Adresses de cette machine : rien ne part sur le réseau, même si le test échoue.
        String[][] refused = {{}, {"https://localhost:9"}, {"localhost:9", "ruffle"}, {"ftp://localhost:9", "ruffle"},
            {"https://localhost:9/path", "ruffle"}, {"https://local host:9", "ruffle"},
            {"https://localhost:port", "ruffle"}, {"https://localhost:9", "--update-client"}};
        PrintStream standardError = System.err;
        for (String[] arguments : refused) {
            ByteArrayOutputStream error = new ByteArrayOutputStream();
            System.setErr(new PrintStream(error, true));
            try {
                assertEquals(2, Relay.run(arguments), String.join(" ", arguments));
            } finally {
                System.setErr(standardError);
            }
            assertEquals("usage: Relay <https://server> [--update-client] <client command...>" + System.lineSeparator(),
                    error.toString(), String.join(" ", arguments));
        }
        assertFalse(Files.exists(RelayLog.defaultFile()));
    }

    @Test
    void relayStartsTheClientAndEndsWithIt() throws Exception {
        relayLog.log("line of the previous run");
        String java = ProcessHandle.current().info().command().orElseThrow();
        Path script = Files.writeString(directory.resolve("Client.java"),
                "class Client { public static void main(String[] a) throws Exception {"
                + " try (var s = new java.net.Socket(\"127.0.0.1\", " + RelayServer.LOGIN_PORT + ")) { }"
                + " System.exit(a.length == 1 && a[0].equals(\"loader.swf\") ? 7 : 1); } }");
        assertEquals(7, Relay.run(new String[] {site.address() + "/", java, script.toString(), "loader.swf"}));
        String log = log();
        assertTrue(log.contains("line of the previous run"), log);
        assertTrue(log.contains("Relay ready for " + site.address() + System.lineSeparator()), log);
        assertTrue(log.contains("No Authelia login: no graphical session"), log);
        assertFalse(log.contains("Client up"), log);
        // le client a pu se connecter au relais, et les ports sont rendus à la fin
        assertEquals("/ws/login", site.nextConnection().path);
        assertPortsReleased();
    }

    @Test
    void clientStartsEvenWhenAnotherRelayHoldsThePorts() throws Exception {
        String java = ProcessHandle.current().info().command().orElseThrow();
        try (ServerSocket taken = new ServerSocket(RelayServer.GAME_PORT, 5, InetAddress.getByName("127.0.0.1"))) {
            assertEquals(0, Relay.run(new String[] {site.address(), java, "--version"}));
        }
        assertTrue(log().contains("Relay not started, a port is already in use (client already open?)"), log());
        assertTrue(log().contains("java.net.BindException"), log());
        assertFalse(log().contains("Relay ready"), log());
    }

    @Test
    void relayAloneSaysWhenItIsReadyAndStopsWithItsInput() throws Exception {
        relayLog.log("line of the previous run");
        PipedOutputStream uplauncher = new PipedOutputStream();
        PipedInputStream input = new PipedInputStream(uplauncher);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        CompletableFuture<Integer> code = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                code.complete(new Relay(site.address(), relayLog).serve(input, new PrintStream(output, true)));
            } catch (Throwable e) {
                code.completeExceptionally(e);
            }
        });
        assertTrue(waitForLog("Relay ready for " + site.address()), log());
        assertEquals("READY" + System.lineSeparator(), output.toString());
        assertTrue(log().contains("line of the previous run"), log());
        // tant que l'entrée est ouverte, le relais tourne
        try (Socket client = new Socket(InetAddress.getByName("127.0.0.1"), RelayServer.LOGIN_PORT)) {
            assertEquals("/ws/login", site.nextConnection().path);
        }
        uplauncher.write("ignored".getBytes());
        assertFalse(code.isDone());
        uplauncher.close();
        assertEquals(0, code.get());
        assertTrue(log().contains("Relay stopped"), log());
        assertFalse(log().contains("Port closed"), log());
        assertPortsReleased();
    }

    @Test
    void secondRelayAloneSaysThePortIsInUse() throws Exception {
        relayLog.log("line of the previous run");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ServerSocket taken = new ServerSocket(RelayServer.HTTP_PORT, 5, InetAddress.getByName("127.0.0.1"))) {
            assertEquals(3, new Relay(site.address(), relayLog).serve(InputStream.nullInputStream(), new PrintStream(output, true)));
        }
        assertEquals("PORT_IN_USE" + System.lineSeparator(), output.toString());
        assertTrue(log().contains("Relay not started, a port is already in use (another client open?)"), log());
        assertTrue(log().contains("line of the previous run"), log());
        assertFalse(log().contains("Relay ready"), log());
    }

    @Test
    void serveArgumentRunsTheRelayAlone() throws Exception {
        InputStream standardInput = System.in;
        PrintStream standardOutput = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        System.setIn(InputStream.nullInputStream());
        System.setOut(new PrintStream(output, true));
        try {
            assertEquals(0, Relay.run(new String[] {site.address(), "--serve"}));
        } finally {
            System.setIn(standardInput);
            System.setOut(standardOutput);
        }
        assertEquals("READY" + System.lineSeparator(), output.toString());
        assertTrue(log().contains("Relay stopped"), log());
    }

    @Test
    void clientIsUpdatedBeforeItStartsWhenAsked() throws Exception {
        // Le dossier courant est celui du client : ici, le site ne répond pas à la liste, rien n'est donc changé.
        String java = ProcessHandle.current().info().command().orElseThrow();
        site.answering = false;
        assertEquals(0, Relay.run(new String[] {site.address(), "--update-client", java, "--version"}));
        assertTrue(log().contains("Client not updated, it starts as it is"), log());
        assertTrue(log().indexOf("Relay ready") < log().indexOf("Client not updated"), log());
    }

    // ---------- Fichiers lang ----------

    @Test
    void langFilesComeFromTheSite() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer lang = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        lang.createContext("/dofus/", exchange -> {
            requests.add(exchange.getRequestURI().toString());
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("empty")) {
                exchange.sendResponseHeaders(200, -1);
            } else if (path.endsWith("missing")) {
                byte[] body = "gone".getBytes();
                exchange.sendResponseHeaders(404, body.length);
                exchange.getResponseBody().write(body);
            } else {
                byte[] body = "&f=fr,é".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/x-lang");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        lang.start();
        try {
            String address = "http://127.0.0.1:" + lang.getAddress().getPort();
            relay = relayTo(address);
            listeners = relay.start(0, 0, 0);
            String local = "http://127.0.0.1:" + listeners.http().getAddress().getPort();
            HttpClient http = HttpClient.newHttpClient();

            HttpResponse<String> found = http.send(HttpRequest.newBuilder(URI.create(local + "/dofus/lang/a%20b.txt?x=1"))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, found.statusCode());
            assertEquals("&f=fr,é", found.body());
            assertEquals("text/x-lang", found.headers().firstValue("Content-Type").orElse(null));
            // le chemin est transmis tel quel, sans ses paramètres
            assertEquals(List.of("/dofus/lang/a%20b.txt"), requests);
            assertFalse(log().contains("200 for"), log());

            HttpResponse<String> empty = http.send(HttpRequest.newBuilder(URI.create(local + "/dofus/empty")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, empty.statusCode());
            assertEquals("", empty.body());
            assertTrue(empty.headers().firstValue("Content-Type").isEmpty());
            // réponse sans corps, et non un corps vide envoyé par morceaux
            assertTrue(empty.headers().firstValue("Transfer-Encoding").isEmpty());

            HttpResponse<String> missing = http.send(HttpRequest.newBuilder(URI.create(local + "/dofus/missing")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(404, missing.statusCode());
            assertEquals("gone", missing.body());
            assertTrue(log().contains("404 for " + address + "/dofus/missing"), log());

            // hors de /dofus/, rien n'est relayé
            assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(local + "/api/oidc")).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(3, requests.size());
        } finally {
            lang.stop(0);
        }
    }

    @Test
    void langFilesAreFetchedAtTheSameTime() throws Exception {
        // Le site ne répond à la première demande que quand la seconde est arrivée.
        CountDownLatch both = new CountDownLatch(2);
        HttpServer lang = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        lang.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        lang.createContext("/dofus/", exchange -> {
            both.countDown();
            boolean together = false;
            try {
                together = both.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] body = (together ? "together" : "alone").getBytes();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        lang.start();
        try {
            String address = "http://127.0.0.1:" + lang.getAddress().getPort();
            relay = relayTo(address);
            listeners = relay.start(0, 0, 0);
            String local = "http://127.0.0.1:" + listeners.http().getAddress().getPort();
            HttpClient http = HttpClient.newHttpClient();
            CompletableFuture<HttpResponse<String>> first = http.sendAsync(
                    HttpRequest.newBuilder(URI.create(local + "/dofus/lang/a.txt")).build(), HttpResponse.BodyHandlers.ofString());
            CompletableFuture<HttpResponse<String>> second = http.sendAsync(
                    HttpRequest.newBuilder(URI.create(local + "/dofus/lang/b.txt")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals("together", first.get().body());
            assertEquals("together", second.get().body());
        } finally {
            lang.stop(0);
        }
    }

    @Test
    void unreachableSiteForALangFileIsLogged() throws Exception {
        site.close();
        listeners = relay.start(0, 0, 0);
        String local = "http://127.0.0.1:" + listeners.http().getAddress().getPort();
        assertThrows(IOException.class, () -> HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(local + "/dofus/lang/x.txt")).build(), HttpResponse.BodyHandlers.ofString()));
        assertTrue(waitForLog("Cannot fetch file from " + site.address()), log());
    }

    // ---------- Messages du site vers le client ----------

    @Test
    void siteMessagesAreWrittenToTheClient() throws IOException {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                Socket local = new Socket(InetAddress.getByName("127.0.0.1"), server.getLocalPort());
                Socket client = server.accept()) {
            FakeWebSocket remote = new FakeWebSocket();
            ClientWriter game = new ClientWriter(client, null, relayLog);
            assertNull(game.onBinary(remote, ByteBuffer.wrap("xxGTM|1yy".getBytes(), 2, 5), true));
            assertEquals("GTM|1", read(local, 5));
            assertEquals(List.of("request 1"), remote.calls);

            assertNull(game.onClose(remote, 1000, "bye"));
            assertTrue(client.isClosed());
            assertTrue(log().contains("The server closed the connection (code 1000)"), log());
            // l'écriture échoue maintenant : la connexion au site est abandonnée
            game.onBinary(remote, ByteBuffer.wrap("late".getBytes()), true);
            assertEquals(List.of("request 1", "abort"), remote.calls);
            game.close();    // déjà fermée : sans effet
        }
    }

    @Test
    void lostSiteConnectionClosesTheClientAndIsLogged() throws IOException {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                Socket local = new Socket(InetAddress.getByName("127.0.0.1"), server.getLocalPort());
                Socket client = server.accept()) {
            new ClientWriter(client, new GameAddressRewriter((port, ticket) -> 15555), relayLog).onError(new FakeWebSocket(), new IOException("network down"));
            assertTrue(client.isClosed());
            assertEquals(-1, local.getInputStream().read());
            assertTrue(log().contains("Connection to the server lost"), log());
            assertTrue(log().contains("java.io.IOException: network down"), log());
            assertTrue(log().contains("\tat relay.RelayTest.lostSiteConnectionClosesTheClientAndIsLogged"), log());
        }
    }

    /** Java n'annonce pas toujours une connexion coupée sans trame de fin : ici, il n'annonce rien. */
    @Test
    void siteThatDisappearsWithoutNoticeDisconnectsTheClient() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                Socket local = connect(server);
                Socket client = server.accept()) {
            FakeWebSocket remote = new FakeWebSocket();
            remote.answeredPings = 2;
            new ClientWriter(client, null, relayLog, Duration.ofMillis(20)).onOpen(remote);
            assertEquals(-1, local.getInputStream().read());
            assertEquals(List.of("request 1", "ping", "ping", "ping"), remote.calls);
            assertTrue(waitForLog("java.io.IOException: connection lost"), log());
        }
    }

    @Test
    void quietSiteKeepsTheClientConnected() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                Socket local = connect(server);
                Socket client = server.accept()) {
            WebSocket remote = siteClient.newWebSocketBuilder()
                    .buildAsync(URI.create(site.address().replace("http", "ws") + "/ws/game"),
                            new ClientWriter(client, null, relayLog, Duration.ofMillis(20)))
                    .join();
            FakeSite.Connection connection = site.nextConnection();
            // les pings arrivent au site pendant que rien d'autre ne passe
            for (int i = 0; i < 3; i++) assertEquals(0, connection.receive(0x9).length);
            connection.send("GTM|1");
            assertEquals("GTM|1", read(local, 5));
            assertFalse(client.isClosed());
            remote.abort();
        }
    }

    // ---------- Journal ----------

    @Test
    void logLinesStartWithTheTime() throws IOException {
        relayLog.log("first");
        relayLog.log("second");
        List<String> lines = Files.readAllLines(RelayLog.defaultFile());
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2})? first"), lines.get(0));
        assertTrue(lines.get(1).endsWith(" second"), lines.get(1));
    }

    // ---------- Outils ----------

    RelayServer relayTo(String address) {
        return new RelayServer(address, siteClient, relayLog);
    }

    static Socket connect(ServerSocket listener) throws IOException {
        Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), listener.getLocalPort());
        socket.setSoTimeout(10_000);
        return socket;
    }

    static String read(Socket socket, int length) throws IOException {
        return new String(socket.getInputStream().readNBytes(length), StandardCharsets.UTF_8);
    }

    /** Un port fermé refuse les connexions un instant après sa fermeture, quand le fil qui l'écoutait s'est arrêté. */
    static void assertRefused(int port) throws Exception {
        for (int i = 0; i < 40; i++) {
            try {
                new Socket(InetAddress.getByName("127.0.0.1"), port).close();
            } catch (IOException e) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("port " + port + " still accepts connections");
    }

    /** Les ports se libèrent quand les fils en attente de connexion se sont arrêtés : un instant après la fermeture. */
    static void assertPortsReleased() throws Exception {
        for (int i = 0; ; i++) {
            try {
                new RelayServer("http://127.0.0.1:9", HttpClient.newHttpClient(),
                        new RelayLog(RelayLog.defaultFile())).start().close();
                return;
            } catch (BindException e) {
                if (i == 40) throw e;
                Thread.sleep(50);
            }
        }
    }

    static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    /**
     * Donne au test un journal vide, à lui seul : les fils du relais d'un test précédent peuvent encore écrire dans le
     * leur.
     */
    static void startLog() throws IOException {
        Path previous = RelayLog.defaultFile();
        Files.deleteIfExists(previous);
        Path file = Files.createTempFile(previous.toAbsolutePath().getParent(), "relay-test", ".log");
        Files.delete(file);
        System.setProperty("emu129.log", file.toString());
    }

    static String log() {
        Path file = RelayLog.defaultFile();
        try {
            return Files.exists(file) ? Files.readString(file) : "";
        } catch (IOException e) {
            return e.toString();
        }
    }

    /** Le journal est écrit par les fils du relais : on lui laisse le temps d'arriver. */
    static boolean waitForLog(String text) throws InterruptedException {
        for (int i = 0; i < 100 && !log().contains(text); i++) Thread.sleep(50);
        return log().contains(text);
    }

    /** Connexion au site qui note seulement ce que le relais lui demande. */
    static final class FakeWebSocket implements WebSocket {
        final List<String> calls = new CopyOnWriteArrayList<>();
        /** Pings réussis avant que la connexion soit perdue. */
        volatile int answeredPings;

        @Override
        public void request(long n) {
            calls.add("request " + n);
        }

        @Override
        public void abort() {
            calls.add("abort");
        }

        @Override
        public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<WebSocket> sendPing(ByteBuffer message) {
            calls.add("ping");
            return answeredPings-- > 0 ? CompletableFuture.completedFuture(this)
                    : CompletableFuture.failedFuture(new IOException("connection lost"));
        }

        @Override
        public CompletableFuture<WebSocket> sendPong(ByteBuffer message) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getSubprotocol() {
            return "";
        }

        @Override
        public boolean isOutputClosed() {
            return false;
        }

        @Override
        public boolean isInputClosed() {
            return false;
        }
    }
}
