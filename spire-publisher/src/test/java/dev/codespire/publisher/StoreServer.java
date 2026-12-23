package dev.codespire.publisher;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsExchange;
import dev.codespire.objectstore.TestAddresses;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.net.ssl.ExtendedSSLSession;

/** A stand-in for the object store: it keeps what a PUT sends and gives it back, or answers as a test says. */
final class StoreServer implements AutoCloseable {

    /** What a real signed link holds, so a test can look for it in the output. */
    static final String SIGNATURE = "TEST0000signature";
    static final String QUERY = "?X-Amz-Credential=TEST-ACCESS-KEY%2F19700101&X-Amz-Signature=" + SIGNATURE;

    private final HttpServer server;

    final Map<String, byte[]> objects = new ConcurrentHashMap<>();

    /** Not 0: every request gets this answer and no content. */
    volatile int answer;

    /** Whether an answer waits until the server stops. */
    volatile boolean silent;

    /** Whether an answer names no size. */
    volatile boolean sizeUnsaid;

    /** Runs when a request arrives, before its answer. */
    volatile Runnable onRequest = () -> { };

    volatile int requests;

    /** The name that the last request was for. */
    volatile String host;

    /** The names that the last request asked a certificate for; empty without TLS. */
    volatile List<String> tlsNames = List.of();

    StoreServer() throws IOException {
        this(HttpServer.create(new InetSocketAddress(0), 0));
    }

    /** @param server not started yet */
    StoreServer(HttpServer server) {
        this.server = server;
        server.createContext("/", this::handle);
        server.start();
    }

    String link(String object) {
        return "http://" + TestAddresses.ofThisMachine() + ":" + server.getAddress().getPort() + "/" + object + QUERY;
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests++;
        onRequest.run();
        host = exchange.getRequestHeaders().getFirst("Host");
        tlsNames = exchange instanceof HttpsExchange secured ? namesIn(secured) : List.of();
        if (silent) {
            return;
        }
        String object = exchange.getRequestURI().getPath().substring(1);
        byte[] sent = exchange.getRequestBody().readAllBytes();
        if (answer != 0) {
            exchange.sendResponseHeaders(answer, -1);
        } else if ("PUT".equals(exchange.getRequestMethod())) {
            objects.put(object, sent);
            exchange.sendResponseHeaders(200, -1);
        } else if (objects.containsKey(object)) {
            exchange.sendResponseHeaders(200, sizeUnsaid ? 0 : objects.get(object).length);
            exchange.getResponseBody().write(objects.get(object));
        } else {
            exchange.sendResponseHeaders(404, -1);
        }
        exchange.close();
    }

    private static List<String> namesIn(HttpsExchange secured) {
        return ((ExtendedSSLSession) secured.getSSLSession()).getRequestedServerNames().stream()
                .map(name -> new String(name.getEncoded(), StandardCharsets.US_ASCII)).toList();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
