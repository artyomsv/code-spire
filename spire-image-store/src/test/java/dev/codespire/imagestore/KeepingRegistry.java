package dev.codespire.imagestore;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A registry that keeps what it gets and gives it back, byte for byte. It can go wrong in the way a test needs. */
final class KeepingRegistry implements AutoCloseable {

    private static final String UPLOAD = "uploads/TEST";

    private static final int NOTHING = -1;

    /** Each request as {@code METHOD path}, in order. */
    final List<String> asked = new CopyOnWriteArrayList<>();

    /** The path of each part that was accepted, and its content type. */
    final List<String> written = new CopyOnWriteArrayList<>();

    final List<String> kinds = new CopyOnWriteArrayList<>();

    final Map<String, byte[]> kept = new ConcurrentHashMap<>();

    /** The number of the write, from 0, that is accepted and not kept. */
    volatile int forgets = NOTHING;

    /** The number of the write, from 0, that is refused. */
    volatile int refuses = NOTHING;

    /** The status of that refusal. */
    volatile int refusal = 403;

    /** The number of the write, from 0, that is kept and still answered with a failure. */
    volatile int failsAfter = NOTHING;

    /** The next deletion gets no answer at all. */
    volatile boolean cutsNextDeletion;

    /** Where tokens are given; null when none is needed. The token "own" saves and reads, and only "remover" deletes. */
    volatile String realm;

    /** Each deletion waits for it. */
    volatile CountDownLatch deletionsMayGo = new CountDownLatch(0);

    private final HttpsServer server;

    private final ExecutorService callers = Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());

    KeepingRegistry() throws IOException {
        server = HttpsServer.create(new InetSocketAddress(0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(TestNetwork.serving()));
        server.setExecutor(callers);
        server.createContext("/", this::answer);
        server.start();
    }

    int port() {
        return server.getAddress().getPort();
    }

    private void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            asked.add(exchange.getRequestMethod() + " " + path);
            byte[] body = exchange.getRequestBody().readAllBytes();
            if (!isLetIn(exchange)) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"" + realm + "\"");
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            if (cutsNextDeletion && exchange.getRequestMethod().equals("DELETE")) {
                cutsNextDeletion = false;
                return;
            }
            switch (exchange.getRequestMethod()) {
                case "POST" -> {
                    exchange.getResponseHeaders().set("Location", path + "TEST");
                    exchange.sendResponseHeaders(202, -1);
                }
                case "PUT" -> exchange.sendResponseHeaders(write(exchange, path, body), -1);
                case "DELETE" -> exchange.sendResponseHeaders(remove(path), -1);
                default -> read(exchange, kept.get(path));
            }
        }
    }

    private boolean isLetIn(HttpExchange exchange) {
        String token = exchange.getRequestMethod().equals("DELETE") ? "remover" : "own";
        return realm == null || ("Bearer " + token).equals(exchange.getRequestHeaders().getFirst("Authorization"));
    }

    private int write(HttpExchange exchange, String path, byte[] body) {
        int number = written.size();
        if (number == refuses) {
            return refusal;
        }
        String query = exchange.getRequestURI().getQuery();
        String name = path.endsWith(UPLOAD) ? path.replace(UPLOAD, query.substring("digest=".length())) : path;
        written.add(name);
        kinds.add(exchange.getRequestHeaders().getFirst("Content-Type"));
        if (number != forgets) {
            kept.put(name, body);
        }
        return number == failsAfter ? 500 : 201;
    }

    private int remove(String path) {
        try {
            deletionsMayGo.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 500;
        }
        return kept.remove(path) == null ? 404 : 202;
    }

    private static void read(HttpExchange exchange, byte[] content) throws IOException {
        if (content == null) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        exchange.sendResponseHeaders(200, content.length);
        exchange.getResponseBody().write(content);
    }

    @Override
    public void close() {
        server.stop(0);
        callers.shutdownNow();
    }
}
