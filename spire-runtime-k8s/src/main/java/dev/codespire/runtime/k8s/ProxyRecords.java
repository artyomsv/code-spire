package dev.codespire.runtime.k8s;

import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.ModelProxyLogParser;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.ProxyLogParser;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What a unit's proxies saw, read from their logs with the parsers the Docker arm uses, so both arms read
 * the same lines the same way. Read once, after salvage and before destroy.
 *
 * <p>The logs are agent-controlled text, so the read is bounded twice: the API server is asked for at most the
 * parsers' own bound ({@code limitBytes}), and no more than that many characters are kept whatever it sends. A proxy
 * pod that is gone (a cancel, an eviction, a destroy) is no record, not a failure. Any other failure is named by the
 * API server's code and reason only ({@link ApiServerFault}); the run worker decides the run without it.
 */
final class ProxyRecords {

    static final int MAX_LOG_CHARS = ProxyLogParser.MAX_LOG_CHARS;

    private static final int READ_CHARS = 8192;

    private static final Logger LOG = LoggerFactory.getLogger(ProxyRecords.class);

    private final KubernetesClient client;

    private final String namespace;

    ProxyRecords(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    /** What the model proxy asked the egress proxy for, then what the agent asked its web proxy for. A gone pod adds none. */
    List<EgressAttempt> egress(String runId) {
        List<EgressAttempt> seen = new ArrayList<>(
                logOf(runId, ProxyPod.EGRESS_PROXY).map(ProxyLogParser::parse).orElse(List.of()));
        webOf(runId).forEach(attempt -> seen.add(attempt.from(EgressAttempt.Source.WEB)));
        return List.copyOf(seen);
    }

    /** A web log that cannot be read costs its own sites only: the model's record decides a failure's cause. */
    private List<EgressAttempt> webOf(String runId) {
        try {
            return logOf(runId, WebPod.WEB_PROXY).map(ProxyLogParser::parse).orElse(List.of());
        } catch (RuntimeCallFailedException unread) {
            LOG.warn("run {}: {}; the sites its agent opened are not recorded", runId, unread.getMessage());
            return List.of();
        }
    }

    /** What the model proxy answered; {@link ModelProxyReport#NONE} when the proxy pod is gone. */
    ModelProxyReport modelProxy(String runId) {
        return logOf(runId, ProxyPod.MODEL_PROXY).map(ModelProxyLogParser::parse).orElse(ModelProxyReport.NONE);
    }

    private Optional<List<String>> logOf(String runId, String container) {
        String what = "could not read the " + container + " log of run " + runId;
        String pod = container.equals(WebPod.WEB_PROXY) ? UnitNames.webPod(runId) : UnitNames.proxyPod(runId);
        try (InputStream log = client.pods().inNamespace(namespace).withName(pod)
                .inContainer(container).limitBytes(MAX_LOG_CHARS).getLogInputStream()) {
            return Optional.of(linesOf(log));
        } catch (KubernetesClientException refused) {
            if (refused.getCode() == HttpURLConnection.HTTP_NOT_FOUND) {
                return Optional.empty();
            }
            throw ApiServerFault.failed(what, refused);
        } catch (IOException | RuntimeException broken) {
            // A read that breaks fails with the transport's own exception, whose message may name the address.
            throw new RuntimeCallFailedException(what + " (" + broken.getClass().getSimpleName() + ")");
        }
    }

    /**
     * The log as lines, at most {@link #MAX_LOG_CHARS} characters of it. A line the bound cut is dropped: a cut
     * line could read as a different, shorter request.
     */
    static List<String> linesOf(InputStream log) throws IOException {
        Reader reader = new InputStreamReader(log, StandardCharsets.UTF_8);
        StringBuilder text = new StringBuilder();
        char[] buffer = new char[READ_CHARS];
        int read;
        while (text.length() < MAX_LOG_CHARS
                && (read = reader.read(buffer, 0, Math.min(buffer.length, MAX_LOG_CHARS - text.length()))) >= 0) {
            text.append(buffer, 0, read);
        }
        boolean isCut = text.length() >= MAX_LOG_CHARS;
        List<String> lines = new ArrayList<>(text.toString().lines().toList());
        if (isCut && !lines.isEmpty() && text.charAt(text.length() - 1) != '\n') {
            lines.removeLast();
        }
        return lines;
    }
}
