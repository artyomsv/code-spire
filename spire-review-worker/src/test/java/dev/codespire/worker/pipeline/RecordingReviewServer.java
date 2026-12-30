package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.codespire.scm.github.GitHubClient;
import dev.codespire.scm.github.GitHubCommentSink;
import dev.codespire.scm.github.GitHubConfig;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Only a successful POST adds a row to either GET. Keep even rejected writes in the wire log. */
final class RecordingReviewServer implements AutoCloseable {
    record Write(Instant at, int reviewId, JsonNode payload) {
        JsonNode comments() {
            return payload.required("comments");
        }

        String body() {
            return payload.required("body").asText();
        }
    }

    private static final String PULL = "/repos/acme/web/pulls/412/";
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpServer server;
    private final List<JsonNode> reviews = new ArrayList<>();
    private final List<JsonNode> threads = new ArrayList<>();
    final List<Write> accepted = new CopyOnWriteArrayList<>();
    final List<Write> refused = new CopyOnWriteArrayList<>();
    final List<String> unexpected = new CopyOnWriteArrayList<>();
    volatile Instant now = Instant.parse("2035-01-01T00:00:00Z");
    volatile boolean refuseNext;
    volatile int requests;

    RecordingReviewServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    GitHubCommentSink sink() {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        GitHubClient client = new GitHubClient(new GitHubConfig(base, "TEST-token", null), mapper);
        return new GitHubCommentSink(client, "TEST-bot");
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests++;
            String route = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
            switch (route) {
                case "POST " + PULL + "reviews" -> submit(exchange);
                case "GET " + PULL + "reviews" -> reply(exchange, 200, reviews);
                case "GET " + PULL + "comments" -> {
                    String query = exchange.getRequestURI().getQuery();
                    int start = 100 * (Integer.parseInt(query.substring(query.lastIndexOf('=') + 1)) - 1);
                    reply(exchange, 200, threads.stream().skip(start).limit(100).toList());
                }
                default -> {
                    unexpected.add(route);
                    reply(exchange, 404, List.of());
                }
            }
        }
    }

    private void submit(HttpExchange exchange) throws IOException {
        JsonNode request = mapper.readTree(exchange.getRequestBody());
        if (refuseNext) {
            refuseNext = false;
            refused.add(new Write(now, 0, request));
            exchange.getResponseHeaders().set("Retry-After", "120");
            reply(exchange, 403, mapper.createObjectNode().put("message",
                    "You have exceeded a secondary rate limit for content creation."));
            return;
        }
        int id = 701 + reviews.size();
        accepted.add(new Write(now, id, request));
        ObjectNode review = mapper.createObjectNode().put("id", id)
                .put("html_url", "https://example.invalid/reviews/" + id)
                .put("commit_id", request.path("commit_id").asText())
                .put("body", request.path("body").asText())
                .put("state", request.path("event").asText().equals("REQUEST_CHANGES")
                        ? "CHANGES_REQUESTED" : "COMMENTED");
        review.putObject("user").put("login", "TEST-bot");
        reviews.add(review);
        for (JsonNode comment : request.path("comments")) addThread(id, comment);
        reply(exchange, 201, review);
    }

    private void addThread(int id, JsonNode comment) {
        ObjectNode row = mapper.createObjectNode().put("path", comment.path("path").asText())
                .put("side", comment.path("side").asText()).put("line", comment.path("line").asInt());
        // A prior review owns the same anchor. Its row comes first and pushes real rows onto page two.
        threads.add(row.deepCopy().put("id", threads.size() + 1).put("pull_request_review_id", 400));
        threads.add(row.put("id", id * 1000 + row.path("line").asInt()).put("pull_request_review_id", id));
    }

    private void reply(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override public void close() {
        server.stop(0);
    }
}
