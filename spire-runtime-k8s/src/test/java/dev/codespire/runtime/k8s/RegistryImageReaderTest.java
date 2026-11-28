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
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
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

    private String indexDigest;

    private String amd64Digest;

    @BeforeEach
    void startRegistry() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        host = "127.0.0.1:" + server.getAddress().getPort();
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
        }
        if (path.equals("/token")) {
            reply(exchange, 200, resource("token.json"), null);
            return;
        }
        if (!("Bearer TEST-token").equals(auth)) {
            String challenge = resource("challenge.txt").trim()
                    .replace("https://ghcr.io/token", "http://" + host + "/token");
            exchange.getResponseHeaders().add("WWW-Authenticate", challenge);
            reply(exchange, 401, "{\"errors\":[]}", null);
            return;
        }
        Object[] route = routes.get(path);
        if (route == null) {
            reply(exchange, 404, "SECRET-BODY-TEXT", null);
            return;
        }
        reply(exchange, (Integer) route[0], (String) route[1], (String) route[2]);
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
}
