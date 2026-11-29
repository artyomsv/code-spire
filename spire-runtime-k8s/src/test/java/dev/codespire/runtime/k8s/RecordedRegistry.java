package dev.codespire.runtime.k8s;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import dev.codespire.runtime.RegistryCredential;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A local registry that replays answers recorded from ghcr.io (see src/test/resources/registry/README.md).
 *
 * <p>Every request but the token one needs {@code Bearer TEST-token}; without it the recorded challenge answers.
 */
final class RecordedRegistry {

    static final String REPOSITORY = "artyomsv/spire-publisher";

    static final String TAG = "0.1.8";

    static final String CONFIG_DIGEST = "sha256:f5c718d943a895736aa39ba6ab967210a8c06de418b09de5bdb9b87c9a5cd39d";

    static final String BASE = "/v2/" + REPOSITORY;

    /** path -> status, body, digest header and, optionally, a Location. */
    final Map<String, Object[]> routes = new ConcurrentHashMap<>();

    /** "path|Authorization" of every request, in order. */
    final List<String> seen = new ArrayList<>();

    /** "path|Host header" of every request, in order. */
    final List<String> hosts = new ArrayList<>();

    final String indexDigest = resource("index.digest").trim();

    final String amd64Digest = resource("amd64.digest").trim();

    /** Where the challenge sends the token request; the registry itself unless a test says otherwise. */
    volatile String realmBase;

    volatile long manifestDelayMillis;

    private final HttpServer server;

    final String host;

    RecordedRegistry() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        host = "127.0.0.1:" + server.getAddress().getPort();
        realmBase = "http://" + host;
        routes.put(BASE + "/manifests/" + TAG, new Object[] {200, resource("index.json"), indexDigest});
        routes.put(BASE + "/manifests/" + amd64Digest, new Object[] {200, resource("amd64-manifest.json"), amd64Digest});
        routes.put(BASE + "/blobs/" + CONFIG_DIGEST, new Object[] {200, resource("amd64-config.json"), null});
        server.createContext("/", this::handle);
        server.start();
    }

    void stop() {
        server.stop(0);
    }

    /** Answers {@code path} with {@code handler} and every other path as recorded. */
    void override(String path, HttpHandler handler) {
        server.removeContext("/");
        server.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().equals(path)) {
                handler.handle(exchange);
                return;
            }
            handle(exchange);
        });
    }

    String port() {
        return host.substring(host.indexOf(':') + 1);
    }

    String image() {
        return host + "/" + REPOSITORY + ":" + TAG;
    }

    RegistryImageReader reader(RegistryCredential credential) {
        return new RegistryImageReader(HttpClient.newHttpClient(), credential);
    }

    void handle(HttpExchange exchange) throws IOException {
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
            challenge(exchange);
            return;
        }
        answer(exchange, routes.get(path));
    }

    private void challenge(HttpExchange exchange) throws IOException {
        String challenge = resource("challenge.txt").trim().replace("https://ghcr.io/token", realmBase + "/token");
        exchange.getResponseHeaders().add("WWW-Authenticate", challenge);
        reply(exchange, 401, "{\"errors\":[]}", null);
    }

    private static void answer(HttpExchange exchange, Object[] route) throws IOException {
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

    static void reply(HttpExchange exchange, int status, String body, String digest) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (digest != null) {
            exchange.getResponseHeaders().add("Docker-Content-Digest", digest);
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    static String resource(String name) {
        try (InputStream in = RecordedRegistry.class.getResourceAsStream("/registry/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(String body) {
        return RegistryImageReader.sha256(body.getBytes(StandardCharsets.UTF_8));
    }
}
