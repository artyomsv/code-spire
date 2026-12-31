package dev.codespire.runtime.k8s;

import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ProxyRecords} against the fabric8 mock API server: a gone pod, a failed read and the bound on what is read.
 * The proxies' real lines are {@code ProxyRecordsIT}'s.
 */
@EnableKubernetesMockClient(crud = true)
class ProxyRecordsTest {

    private static final List<String> CONTAINERS = List.of(ProxyPod.EGRESS_PROXY, ProxyPod.MODEL_PROXY);

    /** The parsers' own bound on distinct hosts (ProxyLogParser.MAX_ATTEMPTS, package-private there). */
    private static final int MAX_ATTEMPTS = 256;

    KubernetesClient client;

    KubernetesMockServer server;

    private ProxyRecords records() {
        return new ProxyRecords(client, NAMESPACE);
    }

    private static String logPath(String runId, String container) {
        return "/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.proxyPod(runId) + "/log?pretty=false&container="
                + container;
    }

    /**
     * Answers every log read of the run the same way, whichever container it names and whether it carries the cap,
     * so each test here answers only for its own rule.
     */
    private void answerEveryRead(String runId, int code, Object body) {
        for (String container : CONTAINERS) {
            String path = logPath(runId, container);
            for (String read : List.of(path, path + "&limitBytes=" + ProxyRecords.MAX_LOG_CHARS)) {
                server.expect().get().withPath(read).andReturn(code, body).always();
            }
        }
    }

    @Test
    void aMissingProxyPodIsNoRecord() {
        String runId = "TEST-run-gone";
        answerEveryRead(runId, 404, new StatusBuilder().withCode(404).withReason("NotFound").build());

        assertEquals(List.of(), records().egress(runId));
        assertEquals(ModelProxyReport.NONE, records().modelProxy(runId));
    }

    @Test
    void anApiFailureIsNamedByCodeAndReasonOnly() {
        String runId = "TEST-run-api-fault";
        answerEveryRead(runId, 500, new StatusBuilder().withCode(500).withReason("InternalError")
                .withMessage("TEST-detail from https://TEST-api.example").build());

        for (RuntimeCallFailedException failed : List.of(
                assertThrows(RuntimeCallFailedException.class, () -> records().egress(runId)),
                assertThrows(RuntimeCallFailedException.class, () -> records().modelProxy(runId)))) {
            String message = failed.getMessage();
            assertTrue(message.endsWith("the API server answered 500 (InternalError)"), message);
            assertFalse(message.contains("http") || message.contains("Status(") || message.contains("TEST-detail"),
                    message);
        }
    }

    @Test
    void theReadIsCappedAtTheParsersBound() throws InterruptedException {
        String runId = "TEST-run-capped";
        answerEveryRead(runId, 200, "");

        records().egress(runId);
        records().modelProxy(runId);

        List<String> logReads = logReads();
        assertEquals(3, logReads.size(), "one read of each proxy, the web proxy's too: " + logReads);
        for (String read : logReads) {
            assertTrue(read.endsWith("&limitBytes=" + ProxyRecords.MAX_LOG_CHARS), read);
        }
    }

    @Test
    void aCappedModelLogKeepsCountsButCannotConfirmTheLastError() {
        String digest = "a".repeat(64);
        String prefix = "spire-model GET /account -> 401\nspire-model POST /model -> 400 error=" + digest + "\n";
        answerEveryRead("TEST-run-complete", 200, prefix);
        assertEquals(digest, records().modelProxy("TEST-run-complete").errorDigestOn(Set.of("/model")));

        // The API cuts the final line at its byte limit, below the parser's character limit.
        String tail = "é".repeat((ProxyRecords.MAX_LOG_CHARS - prefix.length()) / 2 + 1);
        answerEveryRead("TEST-run-cut", 200, prefix + tail);
        ModelProxyReport report = records().modelProxy("TEST-run-cut");
        assertEquals(2, report.requests());
        assertEquals(Map.of("/account", 1), report.unauthorized());
        assertEquals("", report.errorDigestOn(Set.of("/model")));
    }

    @Test
    void aLogOverTheBoundStillParses() {
        String runId = "TEST-run-flood";
        answerEveryRead(runId, 200, flood(9 * 1024 * 1024));

        List<EgressAttempt> attempts = assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> records().egress(runId));

        assertFalse(attempts.isEmpty(), "the lines within the bound are still parsed");
        assertTrue(attempts.size() <= MAX_ATTEMPTS, "attempts: " + attempts.size());
    }

    /** At least {@code chars} characters of egress request lines, each for another TEST- host. */
    private static String flood(int chars) {
        StringBuilder log = new StringBuilder(chars + 128);
        for (int host = 0; log.length() < chars; host++) {
            log.append("CONNECT   Nov 30 00:00:00.000 [1]: Request (file descriptor 5): CONNECT test-host-")
                    .append(host).append(".example:443 HTTP/1.1\n");
        }
        return log.toString();
    }

    /** The paths of every log read the mock server received, in order. */
    private List<String> logReads() throws InterruptedException {
        List<String> reads = new ArrayList<>();
        int received = server.getRequestCount();
        for (int index = 0; index < received; index++) {
            // Already received, so none of these waits.
            String path = server.takeRequest(1, TimeUnit.SECONDS).getPath();
            if (path.contains("/log?")) {
                reads.add(path);
            }
        }
        return reads;
    }
}
