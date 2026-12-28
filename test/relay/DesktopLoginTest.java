package relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sun.net.httpserver.HttpServer;

/** Connexion par Authelia du client de bureau : ce que le site annonce, et le retour du navigateur. */
@Timeout(30)
class DesktopLoginTest {
    static final String STATE = "state-123";
    static final String TOKEN = "~abcDEF_-12";

    HttpServer site;
    String address;
    /** Réponse du faux site à /api/oidc. */
    volatile int oidcStatus = 200;
    volatile String oidcBody = "{\"enabled\":true,\"label\":\"Compte RawZ\"}";
    final AtomicReference<String> oidcAccept = new AtomicReference<>();
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws IOException {
        Files.deleteIfExists(Relay.LOG_FILE);
        site = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        site.createContext("/api/oidc", exchange -> {
            oidcAccept.set(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("Accept"));
            byte[] body = oidcBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(oidcStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        site.start();
        address = "http://127.0.0.1:" + site.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        site.stop(0);
    }

    // ---------- Paramètres du client ----------

    @Test
    void clientIsStartedWithTheAccountAndItsToken() {
        assertEquals(List.of("-PhtmlLogin=rawz", "-PhtmlPassword=~token123", "-PhtmlConfiguration=Perso",
                "-PhtmlServer=En ligne"), DesktopLogin.flashVars(new DesktopLogin.Credentials("rawz", "~token123")));
    }

    @Test
    void parametersGoRightBeforeTheMovie() {
        assertEquals(List.of("ruffle", "--fullscreen", "-Pa=1", "-Pb=2", "loader.swf"), DesktopLogin.withParameters(
                List.of("ruffle", "--fullscreen", "loader.swf"), List.of("-Pa=1", "-Pb=2")));
        assertEquals(List.of("ruffle", "-Pa=1", "loader.swf"),
                DesktopLogin.withParameters(List.of("ruffle", "loader.swf"), List.of("-Pa=1")));
    }

    @Test
    void commandIsLeftAsItIsWithoutParametersOrWithoutMovie() {
        List<String> command = List.of("ruffle", "loader.swf");
        assertSame(command, DesktopLogin.withParameters(command, List.of()));
        List<String> alone = List.of("ruffle");
        assertSame(alone, DesktopLogin.withParameters(alone, List.of("-Pa=1")));
    }

    @Test
    void withoutGraphicalSessionThePlayerIsNotAsked() {
        assertEquals(List.of(), DesktopLogin.parameters(address));
        assertTrue(RelayTest.log().contains("No Authelia login: no graphical session"), RelayTest.log());
        assertNull(oidcAccept.get());
    }

    // ---------- Ce que le site annonce ----------

    @Test
    void buttonTextComesFromTheSite() {
        assertEquals("Compte RawZ", DesktopLogin.autheliaLabel(address));
        assertEquals("GET application/json", oidcAccept.get());
        oidcBody = "{ \"label\" : \"Se connecter\", \"enabled\" :\n true }";
        assertEquals("Se connecter", DesktopLogin.autheliaLabel(address));
        assertEquals("", RelayTest.log());
    }

    @Test
    void buttonHasADefaultText() {
        String defaultLabel = "Se connecter avec Authelia";
        oidcBody = "{\"enabled\":true}";
        assertEquals(defaultLabel, DesktopLogin.autheliaLabel(address));
        oidcBody = "{\"enabled\":true,\"label\":\"\"}";
        assertEquals(defaultLabel, DesktopLogin.autheliaLabel(address));
        oidcBody = "{\"enabled\":true,\"label\":\"" + "x".repeat(61) + "\"}";
        assertEquals(defaultLabel, DesktopLogin.autheliaLabel(address));
        oidcBody = "{\"enabled\":true,\"label\":\"" + "x".repeat(60) + "\"}";
        assertEquals("x".repeat(60), DesktopLogin.autheliaLabel(address));
        oidcBody = "{\"enabled\":true,\"label\":\"a\\\"b\"}";
        assertEquals(defaultLabel, DesktopLogin.autheliaLabel(address));
    }

    @Test
    void noAutheliaWhenTheSiteDoesNotOfferIt() {
        oidcBody = "{\"enabled\":false,\"label\":\"Compte RawZ\"}";
        assertNull(DesktopLogin.autheliaLabel(address));
        assertTrue(RelayTest.log().contains("No Authelia login: " + address + "/api/oidc answered 200 " + oidcBody),
                RelayTest.log());

        oidcStatus = 404;
        oidcBody = "{\"enabled\":true}" + "x".repeat(200);
        assertNull(DesktopLogin.autheliaLabel(address));
        // seul le début de la réponse est gardé dans le journal
        assertTrue(RelayTest.log().contains("answered 404 " + oidcBody.substring(0, 120) + System.lineSeparator()),
                RelayTest.log());

        oidcStatus = 200;
        oidcBody = "";
        assertNull(DesktopLogin.autheliaLabel(address));
    }

    @Test
    void noAutheliaWhenTheSiteIsUnreachable() {
        site.stop(0);
        assertNull(DesktopLogin.autheliaLabel(address));
        assertTrue(RelayTest.log().contains("No Authelia login: java."), RelayTest.log());
        assertNull(DesktopLogin.autheliaLabel("http://invalid host"));
    }

    @Test
    void interruptedQuestionToTheSiteGivesNoAuthelia() {
        Thread.currentThread().interrupt();
        try {
            assertNull(DesktopLogin.autheliaLabel(address));
            // l'interruption reste visible pour celui qui l'a demandée
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    // ---------- Retour du navigateur ----------

    @Test
    void queryIsDecoded() {
        assertEquals(Map.of(), DesktopLogin.query(null));
        assertEquals(Map.of(), DesktopLogin.query(""));
        assertEquals(Map.of("username", "rawz", "token", "~a b&c=é", "empty", ""),
                DesktopLogin.query("username=rawz&token=%7Ea+b%26c%3D%C3%A9&empty=&novalue&=noname"));
        // la première valeur l'emporte
        assertEquals(Map.of("state", "first", "a b", "1"), DesktopLogin.query("state=first&state=second&a%20b=1"));
    }

    @Test
    void stateIsRandomAndFitsInAnAddress() {
        String state = DesktopLogin.randomState();
        assertTrue(state.matches("[A-Za-z0-9_-]{32}"), state);
        assertNotEquals(state, DesktopLogin.randomState());
        assertNotEquals("A".repeat(32), state);
    }

    @Test
    void validReturnGivesTheCredentials() throws Exception {
        CompletableFuture<DesktopLogin.Credentials> received = new CompletableFuture<>();
        HttpServer callback = callback(received);
        try {
            HttpResponse<String> response = get(callback, "state=" + STATE + "&username=Raw_Z-06&token=" + TOKEN);
            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("<p>Connexion réussie : le jeu s'ouvre. Tu peux fermer cet onglet.</p>"),
                    response.body());
            assertEquals("text/html; charset=utf-8", response.headers().firstValue("Content-Type").orElse(null));
            assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(null));
            assertEquals("no-referrer", response.headers().firstValue("Referrer-Policy").orElse(null));
            assertEquals(new DesktopLogin.Credentials("Raw_Z-06", TOKEN), received.get());

            // le lien ne sert qu'une fois
            HttpResponse<String> again = get(callback, "state=" + STATE + "&username=other&token=" + TOKEN);
            assertEquals(400, again.statusCode());
            assertTrue(again.body().contains("<p>Lien de connexion invalide ou déjà utilisé : relance le client.</p>"),
                    again.body());
            assertEquals("no-store", again.headers().firstValue("Cache-Control").orElse(null));
            assertEquals("Raw_Z-06", received.get().username());
        } finally {
            callback.stop(0);
        }
    }

    @Test
    void invalidReturnsAreRefused() throws Exception {
        String valid = "state=" + STATE + "&username=rawz&token=" + TOKEN;
        String[] refused = {
            null,
            "",
            "username=rawz&token=" + TOKEN,
            "state=other&username=rawz&token=" + TOKEN,
            "state=" + STATE + "&token=" + TOKEN,
            "state=" + STATE + "&username=&token=" + TOKEN,
            "state=" + STATE + "&username=raw%20z&token=" + TOKEN,
            "state=" + STATE + "&username=" + "u".repeat(33) + "&token=" + TOKEN,
            "state=" + STATE + "&username=rawz",
            "state=" + STATE + "&username=rawz&token=abcdefgh9",
            "state=" + STATE + "&username=rawz&token=~" + "t".repeat(7),
            "state=" + STATE + "&username=rawz&token=~" + "t".repeat(65),
            "state=" + STATE + "&username=rawz&token=~abc%3Cdefgh",
        };
        CompletableFuture<DesktopLogin.Credentials> received = new CompletableFuture<>();
        HttpServer callback = callback(received);
        try {
            for (String query : refused) {
                assertEquals(400, get(callback, query).statusCode(), String.valueOf(query));
                assertFalse(received.isDone(), String.valueOf(query));
            }
            HttpResponse<String> post = http.send(HttpRequest.newBuilder(uri(callback, valid))
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, post.statusCode());
            assertFalse(received.isDone());

            // limites acceptées : nom de 32 caractères, jeton de 8 et de 64
            for (String token : new String[] {"~" + "t".repeat(8), "~" + "t".repeat(64)}) {
                CompletableFuture<DesktopLogin.Credentials> accepted = new CompletableFuture<>();
                HttpServer other = callback(accepted);
                try {
                    String name = "u".repeat(32);
                    assertEquals(200, get(other, "state=" + STATE + "&username=" + name + "&token=" + token).statusCode());
                    assertEquals(new DesktopLogin.Credentials(name, token), accepted.get());
                } finally {
                    other.stop(0);
                }
            }
        } finally {
            callback.stop(0);
        }
    }

    @Test
    void loginOpensTheSiteAndWaitsForItsReturn() throws Exception {
        FakePlayer player = new FakePlayer(true, "rawz");
        DesktopLogin.Credentials credentials = DesktopLogin.loginInBrowser(address, player, Duration.ofSeconds(20));
        assertEquals(new DesktopLogin.Credentials("rawz", TOKEN), credentials);
        assertTrue(player.opened.toString().matches(
                "http://127\\.0\\.0\\.1:" + site.getAddress().getPort() + "/desktop-login/\\?port=\\d+&state=[A-Za-z0-9_-]{32}"),
                player.opened.toString());
        assertTrue(RelayTest.log().contains("Authelia login received for rawz"), RelayTest.log());
        assertCallbackClosed(player);
    }

    @Test
    void loginGivesUpWhenThePlayerIsTooSlow() throws Exception {
        FakePlayer player = new FakePlayer(true, null);
        assertNull(DesktopLogin.loginInBrowser(address, player, Duration.ofMillis(200)));
        assertTrue(RelayTest.log().contains("Authelia login cancelled or too slow"), RelayTest.log());
        assertCallbackClosed(player);
    }

    @Test
    void loginFailsWhenTheBrowserCannotOpen() {
        FakePlayer player = new FakePlayer(true, null);
        player.browserError = new IOException("no browser");
        IOException e = assertThrows(IOException.class,
                () -> DesktopLogin.loginInBrowser(address, player, Duration.ofSeconds(20)));
        assertEquals("no browser", e.getMessage());
    }

    // ---------- Du lancement aux paramètres du client ----------

    @Test
    void playerWhoChoosesAutheliaStartsLoggedIn() {
        FakePlayer player = new FakePlayer(true, "rawz");
        assertEquals(List.of("-PhtmlLogin=rawz", "-PhtmlPassword=" + TOKEN, "-PhtmlConfiguration=Perso",
                "-PhtmlServer=En ligne"), DesktopLogin.parameters(address, player, Duration.ofSeconds(20)));
        assertEquals("Compte RawZ", player.askedWith);
        assertTrue(RelayTest.log().contains("Server offers Authelia login, asking the player"), RelayTest.log());
    }

    @Test
    void playerWhoChoosesThePasswordGetsTheUsualLoginScreen() {
        FakePlayer player = new FakePlayer(false, "rawz");
        assertEquals(List.of(), DesktopLogin.parameters(address, player, Duration.ofSeconds(20)));
        assertEquals("Compte RawZ", player.askedWith);
        assertNull(player.opened);
        assertTrue(RelayTest.log().contains("Player chose the game password"), RelayTest.log());
    }

    @Test
    void playerIsNotAskedWhenTheSiteDoesNotOfferAuthelia() {
        oidcBody = "{\"enabled\":false}";
        FakePlayer player = new FakePlayer(true, "rawz");
        assertEquals(List.of(), DesktopLogin.parameters(address, player, Duration.ofSeconds(20)));
        assertNull(player.askedWith);
        assertFalse(RelayTest.log().contains("asking the player"), RelayTest.log());
    }

    @Test
    void slowPlayerGetsTheUsualLoginScreen() {
        assertEquals(List.of(), DesktopLogin.parameters(address, new FakePlayer(true, null), Duration.ofMillis(200)));
        assertFalse(RelayTest.log().contains("Authelia login skipped"), RelayTest.log());
    }

    @Test
    void gameOpensWhateverGoesWrong() {
        FakePlayer noBrowser = new FakePlayer(true, null);
        noBrowser.browserError = new IOException("no browser");
        assertEquals(List.of(), DesktopLogin.parameters(address, noBrowser, Duration.ofSeconds(20)));
        assertTrue(RelayTest.log().contains("Authelia login skipped"), RelayTest.log());
        assertTrue(RelayTest.log().contains("java.io.IOException: no browser"), RelayTest.log());

        DesktopLogin.Player noScreen = new DesktopLogin.Player() {
            @Override
            public boolean choosesAuthelia(String label) {
                throw new NoClassDefFoundError("no screen");
            }

            @Override
            public void browse(URI uri) {
                throw new AssertionError("not reached");
            }
        };
        assertEquals(List.of(), DesktopLogin.parameters(address, noScreen, Duration.ofSeconds(20)));
        assertTrue(RelayTest.log().contains("java.lang.NoClassDefFoundError: no screen"), RelayTest.log());
    }

    @Test
    void waitIsFiveMinutes() {
        assertEquals(Duration.ofMinutes(5), DesktopLogin.WAIT);
    }

    // ---------- Outils ----------

    void assertCallbackClosed(FakePlayer player) {
        int port = Integer.parseInt(DesktopLogin.query(player.opened.getRawQuery()).get("port"));
        assertThrows(IOException.class, () -> http.send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/callback")).build(), HttpResponse.BodyHandlers.ofString()));
    }

    /** Joueur qui répond à la question, puis dont le navigateur revient du site avec ce compte (jamais, si null). */
    final class FakePlayer implements DesktopLogin.Player {
        final boolean authelia;
        final String username;
        volatile IOException browserError;
        volatile String askedWith;
        volatile URI opened;

        FakePlayer(boolean authelia, String username) {
            this.authelia = authelia;
            this.username = username;
        }

        @Override
        public boolean choosesAuthelia(String label) {
            askedWith = label;
            return authelia;
        }

        @Override
        public void browse(URI uri) throws IOException {
            if (browserError != null) throw browserError;
            opened = uri;
            if (username == null) return;
            Map<String, String> query = DesktopLogin.query(uri.getRawQuery());
            // le site renvoie le navigateur vers le relais, avec le state reçu
            Thread.ofVirtual().start(() -> {
                try {
                    http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + query.get("port")
                            + "/callback?state=" + query.get("state") + "&username=" + username + "&token=" + TOKEN))
                            .build(), HttpResponse.BodyHandlers.ofString());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
        }
    }

    HttpServer callback(CompletableFuture<DesktopLogin.Credentials> received) throws IOException {
        HttpServer callback = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        callback.createContext("/callback", exchange -> DesktopLogin.receive(exchange, STATE, received));
        callback.start();
        return callback;
    }

    static URI uri(HttpServer callback, String query) {
        return URI.create("http://127.0.0.1:" + callback.getAddress().getPort() + "/callback"
                + (query == null ? "" : "?" + query));
    }

    HttpResponse<String> get(HttpServer callback, String query) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(callback, query)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
