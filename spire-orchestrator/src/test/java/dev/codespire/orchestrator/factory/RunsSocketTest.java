package dev.codespire.orchestrator.factory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.RunResult;
import dev.codespire.orchestrator.web.PageParams;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.sql.DataSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Real HTTP upgrade, real socket frames and committed database rows, without replacing the feed. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = "spire-admin")
class RunsSocketTest {

    @Inject
    FactoryRunProjection runs;

    @Inject
    ObjectMapper mapper;

    @Inject
    DataSource dataSource;

    @Inject
    RunResultSaga saga;

    @TestHTTPResource("/api/ws/runs")
    URI endpoint;

    @AfterEach
    void removeOwnedRows() throws Exception {
        sql("DELETE FROM llm_charge WHERE subject_id LIKE 'run::github:TEST-live/%'");
        try (var connection = dataSource.getConnection(); var statement = connection.prepareStatement(
                "DELETE FROM factory_run WHERE workspace = 'TEST-live'")) {
            statement.executeUpdate();
        }
        sql("DELETE FROM llm_model WHERE name LIKE 'TEST-live-cost-%'");
    }

    /** The list reads its page over REST; a snapshot on open would be a second, unpaged copy of it. */
    @Test
    void openingSendsNoSnapshot() throws Exception {
        try (Feed feed = open()) {
            String first = feed.frames.poll(500, TimeUnit.MILLISECONDS);
            if (first != null) {
                assertTrue(mapper.readTree(first).isObject(), "the socket sent a snapshot on open: " + first);
            }
        }
    }

    @Test
    void aRunAppearsThenStartsFinishesAndGainsItsPullRequestWithoutReopeningTheSocket() throws Exception {
        try (Feed feed = open()) {
            settle(feed);
            String runId = queue();
            assertRow(feed.next(), runId, "queued");
            runs.apply(new RunResult.RunStarted(runId, "TEST-unit"));
            JsonNode running = feed.next();
            assertRow(running, runId, "running");
            assertFalse(running.get("agentStartedAt").isNull());

            runs.apply(new RunResult.RunFinished(runId, "refs/heads/spire/test", List.of(), List.of(), null, false, List.of()));
            JsonNode finished = feed.next();
            assertRow(finished, runId, "succeeded");
            assertTrue(finished.get("prUrl").isNull());
            runs.pullRequestOpened(runId, 42, "https://github.invalid/acme/app/pull/42");
            JsonNode proposed = feed.next();
            assertRow(proposed, runId, "succeeded");
            assertEquals("https://github.invalid/acme/app/pull/42", proposed.get("prUrl").asText());
            assertNull(feed.frames.poll(200, TimeUnit.MILLISECONDS), "one frame per write, including exactly two for finish then proposal");
        }
    }

    @Test
    void dispatchResolutionFailureAndAttentionWritesAlsoPush() throws Exception {
        String runId = queue();
        try (Feed feed = open()) {
            settle(feed);
            runs.dispatchUncertain(runId, "TEST-uncertain");
            assertRow(feed.next(), runId, "dispatch_uncertain");
            assertTrue(runs.resolveAsNeverRan(runId));
            assertRow(feed.next(), runId, "failed");
            requeue(runId);
            assertRow(feed.next(), runId, "queued");
            runs.dispatchFailed(runId, "TEST-failed");
            assertRow(feed.next(), runId, "failed");
            requeue(runId);
            assertRow(feed.next(), runId, "queued");
            runs.dispatchUncertain(runId, "TEST-uncertain");
            assertRow(feed.next(), runId, "dispatch_uncertain");
            assertTrue(runs.resolveAsStarted(runId));
            assertRow(feed.next(), runId, "failed");
            runs.apply(new RunResult.RunStarted(runId, "TEST-unit"));
            assertRow(feed.next(), runId, "running");
            runs.apply(new RunResult.RunFailed(runId, "SANDBOX_UNREACHABLE", "TEST-crash", true, null, List.of()));
            assertRow(feed.next(), runId, "failed");
            runs.pullRequestFailed(runId, "TEST-proposal-error");
            assertEquals("TEST-proposal-error", feed.next().get("prError").asText());
            assertTrue(runs.acknowledgeAttention(runId));
            assertRow(feed.next(), runId, "failed");
        }
    }

    @Test
    void listOneFindsOnlyTheRequestedRowAndSharesEveryListField() {
        String mine = queue();
        queue(); // A newer row would be returned if listOne forgot the run-id predicate.
        var expected = runs.list(new FactoryRunProjection.RunFilter(null, null, null, new PageParams(0, 200))).stream()
                .filter(row -> row.runId().equals(mine)).findFirst().orElseThrow();
        assertEquals(expected, runs.listOne(mine).orElseThrow());
        assertTrue(runs.listOne("run::github:TEST-live/app:missing:1").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancelled", "delivered_nothing", "delivered_unfinished", "push_gate_refused"})
    void everyOtherTerminalStatusIsPushed(String status) throws Exception {
        String runId = queue();
        RunResult result = switch (status) {
            case "cancelled" -> new RunResult.RunFailed(runId, "CANCELLED", "TEST-cancel", false, null, List.of());
            case "delivered_nothing" -> new RunResult.RunFinished(runId, null, List.of(), List.of(), null, false, List.of());
            case "delivered_unfinished" -> new RunResult.RunFinished(runId, "refs/heads/spire/test", List.of(), List.of(), null, true, List.of());
            default -> new RunResult.RunFinished(runId, null, List.of(),
                    List.of(new RunResult.BlockedChange("secrets.txt", "TEST-blocked")), null, false, List.of());
        };
        try (Feed feed = open()) {
            settle(feed);
            runs.apply(result);
            assertRow(feed.next(), runId, status);
            assertNull(feed.frames.poll(200, TimeUnit.MILLISECONDS), "one result must produce one push");
        }
    }

    @Test
    void aBrokenBroadcasterCannotFailACommittedProjectionWrite() {
        FactoryRunProjection subject = new FactoryRunProjection();
        subject.dataSource = dataSource;
        subject.broadcaster = new RunsBroadcaster() {
            @Override
            public void push(String runId) {
                throw new IllegalStateException("TEST-broadcast-failed");
            }
        };
        String runId = queue();
        assertDoesNotThrow(() -> subject.apply(new RunResult.RunStarted(runId, "TEST-unit")));
        assertEquals("running", runs.find(runId).orElseThrow().status());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void spendArrivesAfterTheTerminalStatusWithoutNeedingAPullRequestWrite(boolean fix) throws Exception {
        String model = "TEST-live-cost-" + UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        sql("INSERT INTO llm_model (id, type, name, label, pricing_mode) VALUES (?, 'openai', ?, ?, 'METERED')",
                modelId, model, model);
        sql("INSERT INTO llm_model_rate (model_id, token_type, rate_millicents_per_million) "
                + "VALUES (?, 'INPUT', 1000000), (?, 'OUTPUT', 1000000)", modelId, modelId);
        String runId = "run::github:TEST-live/app:" + UUID.randomUUID() + ":1";
        var row = new FactoryRunProjection.QueuedRun(runId, "codex", model, "main", "TEST-SHA",
                "feature/test", "TEST-bot", null);
        if (fix) row = row.asFixFor("review::TEST-live/app#42", "TEST-finding", "comment-" + UUID.randomUUID());
        assertTrue(runs.queued(row, "TEST-task", null));
        try (Feed feed = open()) {
            settle(feed);
            saga.on(new RunResult.RunFinished(runId, fix ? "refs/heads/feature/test" : null,
                    List.of(), List.of(), Map.of("INPUT", 100L, "OUTPUT", 40L), false, List.of()));

            JsonNode terminal = feed.next();
            assertRow(terminal, runId, fix ? "succeeded" : "delivered_nothing");
            assertTrue(terminal.get("cost").get("millicents").isNull(), "the outcome arrives before charging");
            JsonNode charged = feed.next();
            assertRow(charged, runId, fix ? "succeeded" : "delivered_nothing");
            assertEquals(140, charged.get("cost").get("millicents").asLong());
            assertTrue(charged.get("prUrl").isNull(), "neither outcome needs a new PR");
            assertEquals(new RunSpend(140, 0, Map.of("INPUT", 100L, "OUTPUT", 40L), null), runs.find(runId).orElseThrow().spend());
            assertNull(feed.frames.poll(200, TimeUnit.MILLISECONDS));
        }
    }

    /**
     * A socket is registered a moment after its handshake, and nothing is sent on open, so a case first writes until a
     * frame names one of its own runs; from then on the socket hears every write. Frames for those marker runs, and any
     * other test's stragglers, are drained before the case starts counting.
     */
    private void settle(Feed feed) throws Exception {
        java.util.Set<String> markers = new java.util.HashSet<>();
        markers.add(queue());
        java.time.Instant deadline = java.time.Instant.now().plusSeconds(10);
        while (java.time.Instant.now().isBefore(deadline)) {
            String frame = feed.frames.poll(300, TimeUnit.MILLISECONDS);
            if (frame == null) {
                markers.add(queue());
                continue;
            }
            if (markers.stream().anyMatch(frame::contains)) {
                while (feed.frames.poll(300, TimeUnit.MILLISECONDS) != null) {
                    // drained: a marker's own later frames and earlier cases' stragglers
                }
                return;
            }
        }
        fail("no frame reached the runs socket");
    }

    private void sql(String query, Object... args) throws Exception {
        try (var connection = dataSource.getConnection(); var statement = connection.prepareStatement(query)) {
            for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
            statement.executeUpdate();
        }
    }

    private void assertRow(JsonNode row, String runId, String status) {
        assertTrue(row.isObject());
        assertEquals(runId, row.get("runId").asText());
        assertEquals(status, row.get("status").asText());
    }

    private String queue() {
        String runId = "run::github:TEST-live/app:" + UUID.randomUUID() + ":1";
        requeue(runId);
        return runId;
    }

    private void requeue(String runId) {
        assertTrue(runs.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-MODEL",
                "main", "TEST-SHA", "spire/test", "TEST-bot", null), "TEST-task", null));
    }

    private Feed open() throws Exception {
        Feed feed = new Feed();
        feed.socket = feed.client.newWebSocketBuilder()
                .buildAsync(URI.create(endpoint.toString().replaceFirst("^http", "ws")), feed)
                .get(10, TimeUnit.SECONDS);
        return feed;
    }

    private final class Feed implements WebSocket.Listener, AutoCloseable {
        final HttpClient client = HttpClient.newHttpClient();
        final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        final StringBuilder fragments = new StringBuilder();
        WebSocket socket;

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            fragments.append(data);
            if (last) {
                frames.add(fragments.toString());
                fragments.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        JsonNode next() throws Exception {
            String frame = frames.poll(10, TimeUnit.SECONDS);
            assertNotNull(frame, "the live runs socket delivered no frame");
            return mapper.readTree(frame);
        }

        @Override
        public void close() {
            if (socket != null) socket.abort();
            client.close();
        }
    }
}
