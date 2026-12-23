package dev.codespire.publisher;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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

    volatile int requests;

    StoreServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String link(String object) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/" + object + QUERY;
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests++;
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

    @Override
    public void close() {
        server.stop(0);
    }
}
