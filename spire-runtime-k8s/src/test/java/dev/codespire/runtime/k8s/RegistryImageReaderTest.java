package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.RegistryCredential;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Replays answers recorded from ghcr.io (see src/test/resources/registry/README.md). */
class RegistryImageReaderTest {

    private static final String REPOSITORY = "artyomsv/spire-publisher";

    private static final String TAG = "0.1.8";

    private HttpServer server;

    private String host;

    /** path -> status, body, digest header. */
    private final Map<String, Object[]> routes = new ConcurrentHashMap<>();

    /** "path|Authorization" of every request, in order. */
    private final List<String> seen = new ArrayList<>();

    /** "path|Host header" of every request, in order. */
    private final List<String> hosts = new ArrayList<>();

    /** Where the challenge sends the token request; the registry itself unless a test says otherwise. */
    private volatile String realmBase;

    private volatile long manifestDelayMillis;

    private String indexDigest;

    private String amd64Digest;

    @BeforeEach
    void startRegistry() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        host = "127.0.0.1:" + server.getAddress().getPort();
        realmBase = "http://" + host;
        indexDigest = resource("index.digest").trim();
        amd64Digest = resource("amd64.digest").trim();
        String configDigest = "sha256:f5c718d943a895736aa39ba6ab967210a8c06de418b09de5bdb9b87c9a5cd39d";
        String base = "/v2/" + REPOSITORY;
        routes.put(base + "/manifests/" + TAG, new Object[] {200, resource("index.json"), indexDigest});
        routes.put(base + "/manifests/" + amd64Digest, new Object[] {200, resource("amd64-manifest.json"), amd64Digest});
        routes.put(base + "/blobs/" + configDigest, new Object[] {200, resource("amd64-config.json"), null});
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopRegistry() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        synchronized (seen) {
            seen.add(path + "|" + auth);
            hosts.add(path + "|" + exchange.getRequestHeaders().getFirst("Host"));
        }
        if (path.startsWith("/cdn/")) {
            reply(exchange, 200, resource("amd64-config.json"), null);
            return;
        }
        if (path.contains("/manifests/") && manifestDelayMillis > 0) {
            sleep(manifestDelayMillis);
        }
        if (path.equals("/token")) {
            reply(exchange, 200, resource("token.json"), null);
            return;
        }
        if (!("Bearer TEST-token").equals(auth)) {
            String challenge = resource("challenge.txt").trim()
                    .replace("https://ghcr.io/token", realmBase + "/token");
            exchange.getResponseHeaders().add("WWW-Authenticate", challenge);
            reply(exchange, 401, "{\"errors\":[]}", null);
            return;
        }
        Object[] route = routes.get(path);
        if (route == null) {
            reply(exchange, 404, "SECRET-BODY-TEXT", null);
            return;
        }
        if (route.length > 3) {
            exchange.getResponseHeaders().add("Location", (String) route[3]);
        }
        reply(exchange, (Integer) route[0], (String) route[1], (String) route[2]);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void reply(HttpExchange exchange, int status, String body, String digest) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (digest != null) {
            exchange.getResponseHeaders().add("Docker-Content-Digest", digest);
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String resource(String name) {
        try (InputStream in = RegistryImageReaderTest.class.getResourceAsStream("/registry/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private RegistryImageReader reader(RegistryCredential credential) {
        return new RegistryImageReader(HttpClient.newHttpClient(), credential);
    }

    private String image() {
        return host + "/" + REPOSITORY + ":" + TAG;
    }

    @Test
    void labelsAndPinComeFromTheRecordedIndex() {
        ImageDescription described = reader(null).describe(image());

        assertEquals("spire-publisher", described.labels().get("org.opencontainers.image.title"));
        assertEquals(host + "/" + REPOSITORY + "@" + indexDigest, described.pinned());
    }

    @Test
    void thePinIsTheIndexDigestNotThePlatformManifests() {
        String pinned = reader(null).describe(image()).pinned();

        assertTrue(pinned.endsWith("@" + indexDigest), pinned);
        assertFalse(pinned.contains(amd64Digest), pinned);
    }

    @Test
    void aSingleManifestImageWorksToo() {
        routes.put("/v2/" + REPOSITORY + "/manifests/" + TAG,
                new Object[] {200, resource("amd64-manifest.json"), amd64Digest});

        ImageDescription described = reader(null).describe(image());

        assertEquals(host + "/" + REPOSITORY + "@" + amd64Digest, described.pinned());
        assertEquals("spire-publisher", described.labels().get("org.opencontainers.image.title"));
    }

    @Test
    void anAnonymousTokenIsFetchedOnAChallenge() {
        reader(null).describe(image());

        synchronized (seen) {
            assertTrue(seen.contains("/v2/" + REPOSITORY + "/manifests/" + TAG + "|null"), seen.toString());
            assertTrue(seen.contains("/token|null"), seen.toString());
            assertTrue(seen.contains("/v2/" + REPOSITORY + "/manifests/" + TAG + "|Bearer TEST-token"), seen.toString());
        }
    }

    @Test
    void aCredentialIsSentOnlyToTheTokenRealm() {
        reader(new RegistryCredential(host, "test-user", "TEST-secret")).describe(image());

        String basic = "Basic " + Base64.getEncoder().encodeToString("test-user:TEST-secret".getBytes(StandardCharsets.UTF_8));
        synchronized (seen) {
            assertTrue(seen.contains("/token|" + basic), seen.toString());
            for (String request : seen) {
                if (!request.startsWith("/token")) {
                    assertFalse(request.contains("Basic"), request);
                }
            }
        }
    }

    @Test
    void aCredentialForAnotherRegistryIsNotSent() {
        reader(new RegistryCredential("registry.acme.example", "test-user", "TEST-secret")).describe(image());

        synchronized (seen) {
            assertTrue(seen.contains("/token|null"), seen.toString());
            assertTrue(seen.stream().noneMatch(request -> request.contains("Basic")), seen.toString());
        }
    }

    @Test
    void aMissingTagThrowsAndNamesTheImageNotTheReply() {
        String missing = host + "/" + REPOSITORY + ":9.9.9";

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> reader(null).describe(missing));

        assertTrue(refused.getMessage().contains(REPOSITORY + ":9.9.9"), refused.getMessage());
        assertFalse(refused.getMessage().contains("SECRET-BODY-TEXT"), refused.getMessage());
    }

    @Test
    void anImageWithNoLabelsAnswersAnEmptyMap() {
        String configDigest = "sha256:f5c718d943a895736aa39ba6ab967210a8c06de418b09de5bdb9b87c9a5cd39d";
        routes.put("/v2/" + REPOSITORY + "/blobs/" + configDigest, new Object[] {200, "{\"config\":{}}", null});

        ImageDescription described = reader(null).describe(image());

        assertTrue(described.labels().isEmpty());
        assertNull(described.labels().get("org.opencontainers.image.title"));
    }

    @Test
    void aTagOfLatestOrNoTagIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> reader(null).describe(host + "/" + REPOSITORY + ":latest"));
        assertThrows(IllegalArgumentException.class, () -> reader(null).describe(host + "/" + REPOSITORY));
        synchronized (seen) {
            assertTrue(seen.isEmpty(), seen.toString());
        }
    }

    @Test
    void aManifestOverTheLimitFailsNamingTheImageNotTheBody() {
        routes.put("/v2/" + REPOSITORY + "/manifests/" + TAG, new Object[] {200, "SECRET-BODY-TEXT".repeat(300_000), null});

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> reader(null).describe(image()));

        assertTrue(refused.getMessage().contains(REPOSITORY + ":" + TAG), refused.getMessage());
        assertFalse(refused.getMessage().contains("SECRET-BODY-TEXT"), refused.getMessage());
    }

    @Test
    void aTokenReplyOverTheLimitFailsNamingTheImage() {
        // 64 KiB is the cap of a token reply; this one is a valid JSON document a little over it.
        String huge = "{\"token\":\"" + "A".repeat(70 * 1024) + "\"}";
        server.removeContext("/");
        server.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().equals("/token")) {
                reply(exchange, 200, huge, null);
                return;
            }
            handle(exchange);
        });

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> reader(null).describe(image()));

        assertTrue(refused.getMessage().contains(REPOSITORY + ":" + TAG), refused.getMessage());
        assertFalse(refused.getMessage().contains("AAAA"), refused.getMessage());
    }

    @Test
    void aMalformedTokenReplyReachesNoMessageAndNoCause() {
        // Jackson's message quotes the input ("Unrecognized token ..."), so a cause carrying it leaks the reply.
        server.removeContext("/");
        server.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().equals("/token")) {
                reply(exchange, 200, "SECRETTOKENTEXT not json", null);
                return;
            }
            handle(exchange);
        });

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> reader(null).describe(image()));

        assertTrue(refused.getMessage().contains(REPOSITORY), refused.getMessage());
        for (Throwable link = refused; link != null; link = link.getCause()) {
            String text = String.valueOf(link.getMessage());
            assertFalse(text.contains("SECRETTOKENTEXT"), link.getClass().getName() + ": " + text);
        }
    }

    @Test
    void aSlowRegistryHitsTheDeadlineAndTheMessageNamesTheImage() {
        manifestDelayMillis = 3000;
        RegistryImageReader impatient = new RegistryImageReader(HttpClient.newHttpClient(), null, Duration.ofMillis(500));

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> impatient.describe(image()));

        assertTrue(refused.getMessage().contains(REPOSITORY + ":" + TAG), refused.getMessage());
    }

    @Test
    void aCredentialIsNeverSentToAPlainHttpRealmThatIsNotLoopback() {
        realmBase = "http://127.0.0.1.attacker.example:1";

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> reader(new RegistryCredential(host, "test-user", "TEST-secret")).describe(image()));

        assertTrue(refused.getMessage().contains(REPOSITORY), refused.getMessage());
        assertFalse(refused.getMessage().contains("TEST-secret"), refused.getMessage());
        synchronized (seen) {
            assertTrue(seen.stream().noneMatch(request -> request.contains("Basic")), seen.toString());
        }
    }

    @Test
    void theLoopbackRuleComparesTheHostExactly() {
        assertTrue(RegistryImageReader.isLoopbackHost("localhost:5000"));
        assertTrue(RegistryImageReader.isLoopbackHost("127.0.0.1:5000"));
        assertTrue(RegistryImageReader.isLoopbackHost("[::1]:5000"));
        assertFalse(RegistryImageReader.isLoopbackHost("127.0.0.1.attacker.example"));
        assertFalse(RegistryImageReader.isLoopbackHost("localhost.attacker.example:5000"));
        assertEquals("https", RegistryImageReader.Reference.parse("127.0.0.1.attacker.example/a/b:1").scheme());
        assertEquals("http", RegistryImageReader.Reference.parse("127.0.0.1:5000/a/b:1").scheme());
        assertTrue(RegistryImageReader.mayCarryCredential(URI.create("https://auth.acme.example/token")));
        assertFalse(RegistryImageReader.mayCarryCredential(URI.create("http://auth.acme.example/token")));
        assertFalse(RegistryImageReader.mayCarryCredential(URI.create("http://127.0.0.1.attacker.example/token")));
        assertTrue(RegistryImageReader.mayCarryCredential(URI.create("http://127.0.0.1:5000/token")));
    }

    @Test
    void aRedirectedBlobCarriesNoAuthorizationAndNeverReachesAnotherHostWithTheToken() {
        String configDigest = "sha256:f5c718d943a895736aa39ba6ab967210a8c06de418b09de5bdb9b87c9a5cd39d";
        String port = host.substring(host.indexOf(':') + 1);
        routes.put("/v2/" + REPOSITORY + "/blobs/" + configDigest,
                new Object[] {302, "", null, "http://localhost:" + port + "/cdn/blob"});

        ImageDescription described = reader(null).describe(image());

        assertEquals("spire-publisher", described.labels().get("org.opencontainers.image.title"));
        synchronized (seen) {
            assertTrue(seen.contains("/cdn/blob|null"), seen.toString());
            assertTrue(seen.stream().noneMatch(request -> request.startsWith("/cdn/") && request.contains("Bearer")), seen.toString());
            assertTrue(hosts.contains("/cdn/blob|localhost:" + port), hosts.toString());
        }
    }

    @Test
    void aMissingDigestHeaderPinsTheSha256OfTheBody() throws Exception {
        String body = resource("amd64-manifest.json");
        routes.put("/v2/" + REPOSITORY + "/manifests/" + TAG, new Object[] {200, body, null});
        String expected = "sha256:" + java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));

        assertEquals(host + "/" + REPOSITORY + "@" + expected, reader(null).describe(image()).pinned());
    }

    @Test
    void aDigestReferenceIsReturnedAsIs() {
        String pinnedImage = host + "/" + REPOSITORY + "@" + amd64Digest;

        ImageDescription described = reader(null).describe(pinnedImage);

        assertEquals(pinnedImage, described.pinned());
        assertEquals("spire-publisher", described.labels().get("org.opencontainers.image.title"));
    }
}
